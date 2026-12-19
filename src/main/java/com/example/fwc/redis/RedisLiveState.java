package com.example.fwc.redis;

import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.LiveState;
import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Live state in Redis, shared by every controller instance. Only called under the engine lock, so
 * multi-step updates need no Redis transactions; a crash midway is caught by the dirty marker.
 *
 * <pre>
 * fwc:campaigns            hash   campaignId -> campaign JSON
 * fwc:campaign-order       zset   campaignId scored by createdAt
 * fwc:devices:{campaignId} hash   deviceId -> device JSON
 * fwc:states:{campaignId}  hash   deviceId -> state (to adjust the counts on change)
 * fwc:counts:{campaignId}  hash   state -> number of devices
 * fwc:loaded / fwc:dirty   string markers for {@link #isClean()}
 * </pre>
 */
@Component
public class RedisLiveState implements LiveState {
    static final String CAMPAIGNS = "fwc:campaigns";
    static final String ORDER = "fwc:campaign-order";
    static final String LOADED = "fwc:loaded";
    static final String DIRTY = "fwc:dirty";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public RedisLiveState(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    private static String devicesKey(String id) { return "fwc:devices:" + id; }
    private static String statesKey(String id) { return "fwc:states:" + id; }
    private static String countsKey(String id) { return "fwc:counts:" + id; }

    @Override
    public boolean isClean() {
        var markers = redis.opsForValue().multiGet(List.of(LOADED, DIRTY));
        return markers != null && markers.get(0) != null && markers.get(1) == null;
    }

    @Override
    public void reload(List<Campaign> campaigns, List<StoredDevice> devices) {
        var keys = new ArrayList<>(List.of(CAMPAIGNS, ORDER, LOADED));
        for (Object id : redis.opsForHash().keys(CAMPAIGNS)) {
            keys.addAll(List.of(devicesKey((String) id), statesKey((String) id), countsKey((String) id)));
        }
        redis.delete(keys);

        var byCampaign = devices.stream().collect(Collectors.groupingBy(StoredDevice::campaignId,
                Collectors.mapping(StoredDevice::device, Collectors.toList())));
        for (Campaign c : campaigns) create(c, byCampaign.getOrDefault(c.id(), List.of()));
        redis.opsForValue().set(LOADED, "1");
        redis.delete(DIRTY);
    }

    @Override public void markDirty() { redis.opsForValue().set(DIRTY, "1"); }
    @Override public void markClean() { redis.delete(DIRTY); }

    @Override
    public List<Campaign> campaigns() {
        var ids = redis.opsForZSet().range(ORDER, 0, -1);
        if (ids == null || ids.isEmpty()) return List.of();
        return redis.<String, String>opsForHash().multiGet(CAMPAIGNS, List.copyOf(ids)).stream()
                .filter(Objects::nonNull).map(s -> read(s, Campaign.class)).toList();
    }

    @Override
    public Campaign campaign(String id) {
        String s = redis.<String, String>opsForHash().get(CAMPAIGNS, id);
        return s == null ? null : read(s, Campaign.class);
    }

    @Override
    public Collection<DeviceUpgrade> devices(String campaignId) {
        return redis.<String, String>opsForHash().values(devicesKey(campaignId)).stream()
                .map(s -> read(s, DeviceUpgrade.class)).toList();
    }

    @Override
    public DeviceUpgrade device(String campaignId, String deviceId) {
        String s = redis.<String, String>opsForHash().get(devicesKey(campaignId), deviceId);
        return s == null ? null : read(s, DeviceUpgrade.class);
    }

    @Override
    public Map<DeviceState, Long> counts(String campaignId) {
        var out = new EnumMap<DeviceState, Long>(DeviceState.class);
        redis.<String, String>opsForHash().entries(countsKey(campaignId))
                .forEach((state, n) -> out.put(DeviceState.valueOf(state), Long.parseLong(n)));
        return out;
    }

    @Override
    public void put(Campaign c) {
        String body = write(c);
        pipeline(ops -> {
            ops.opsForHash().put(CAMPAIGNS, c.id(), body);
            ops.opsForZSet().add(ORDER, c.id(), c.createdAt());
        });
    }

    @Override
    public void put(String campaignId, DeviceUpgrade d) {
        String before = redis.<String, String>opsForHash().get(statesKey(campaignId), d.deviceId());
        String after = d.state().name();
        String body = write(d);
        pipeline(ops -> {
            ops.opsForHash().put(devicesKey(campaignId), d.deviceId(), body);
            if (!after.equals(before)) {
                ops.opsForHash().put(statesKey(campaignId), d.deviceId(), after);
                if (before != null) ops.opsForHash().increment(countsKey(campaignId), before, -1);
                ops.opsForHash().increment(countsKey(campaignId), after, 1);
            }
        });
    }

    @Override
    public void create(Campaign c, List<DeviceUpgrade> targets) {
        var bodies = new LinkedHashMap<String, String>();
        var states = new LinkedHashMap<String, String>();
        var counts = new EnumMap<DeviceState, Long>(DeviceState.class);
        for (DeviceUpgrade d : targets) {
            bodies.put(d.deviceId(), write(d));
            states.put(d.deviceId(), d.state().name());
            counts.merge(d.state(), 1L, Long::sum);
        }
        var countFields = new HashMap<String, String>();
        counts.forEach((s, n) -> countFields.put(s.name(), Long.toString(n)));
        String body = write(c);
        pipeline(ops -> {
            ops.opsForHash().put(CAMPAIGNS, c.id(), body);
            ops.opsForZSet().add(ORDER, c.id(), c.createdAt());
            if (!bodies.isEmpty()) {
                ops.opsForHash().putAll(devicesKey(c.id()), bodies);
                ops.opsForHash().putAll(statesKey(c.id()), states);
                ops.opsForHash().putAll(countsKey(c.id()), countFields);
            }
        });
    }

    private void pipeline(java.util.function.Consumer<RedisOperations<String, String>> commands) {
        redis.executePipelined(new SessionCallback<Object>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> Object execute(RedisOperations<K, V> operations) throws DataAccessException {
                commands.accept((RedisOperations<String, String>) operations);
                return null;
            }
        });
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private <T> T read(String s, Class<T> type) {
        try {
            return json.readValue(s, type);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
