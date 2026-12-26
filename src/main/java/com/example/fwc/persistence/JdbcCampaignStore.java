package com.example.fwc.persistence;

import com.example.fwc.core.CampaignStore;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Event;
import com.example.fwc.core.Model.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link CampaignStore} in SQL. Plain JDBC, not an ORM: the engine depends on exactly which rows a
 * statement locks and on reading the row as it is after the lock is granted, not a cached copy.
 *
 * <p>READ COMMITTED, because MySQL's default level also locks gaps between rows, which would make
 * unrelated devices wait for each other.
 */
@Component
public class JdbcCampaignStore implements CampaignStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcCampaignStore.class);
    private static final int MAX_ATTEMPTS = 5;
    private static final int CHUNK = 1000;

    static final RowMapper<Campaign> CAMPAIGN = (rs, i) -> new Campaign(rs.getString("id"),
            new CampaignRequest(rs.getString("target_version"), rs.getString("image_url"),
                    new DeviceFilter(rs.getString("filter_current_version")), rs.getInt("max_concurrent"),
                    rs.getDouble("failure_threshold_percent")),
            CampaignStatus.valueOf(rs.getString("status")), rs.getInt("base_succeeded"), rs.getInt("base_failed"),
            rs.getLong("created_at"));

    static final RowMapper<DeviceUpgrade> UPGRADE = (rs, i) -> new DeviceUpgrade(rs.getString("device_id"),
            DeviceState.valueOf(rs.getString("state")), rs.getString("command_key"), rs.getInt("attempts"),
            rs.getLong("state_since"), rs.getLong("not_before"), rs.getString("reason"),
            rs.getObject("fault_code", Integer.class));

    private final NamedParameterJdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public JdbcCampaignStore(NamedParameterJdbcTemplate db, PlatformTransactionManager transactions, ObjectMapper json) {
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.json = json;
    }

    @Override
    public <T> T transaction(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> work.get());
            } catch (PessimisticLockingFailureException e) {
                if (attempt == MAX_ATTEMPTS) throw e;
                log.info("Transaction retried after a lock conflict: attempt={} cause={}", attempt, e.getMessage());
            }
        }
    }

    @Override
    public void create(Campaign campaign, List<DeviceUpgrade> devices) {
        db.update("""
                INSERT INTO campaigns (id, target_version, image_url, filter_current_version, max_concurrent,
                    failure_threshold_percent, status, base_succeeded, base_failed, created_at)
                VALUES (:id, :target, :image, :current, :max, :threshold, :status, :baseSucceeded, :baseFailed, :created)
                """, params(campaign));
        db.batchUpdate("""
                INSERT INTO device_upgrades (campaign_id, device_id, state, command_key, attempts, state_since,
                    not_before, reason, fault_code)
                VALUES (:campaign, :device, :state, :key, :attempts, :since, :notBefore, :reason, :fault)
                """, params(campaign.id(), devices));
    }

    @Override
    public Optional<Campaign> campaign(String id) {
        return selectCampaign(id, "");
    }

    @Override
    public Optional<Campaign> lockCampaign(String id) {
        return selectCampaign(id, " FOR UPDATE");
    }

    @Override
    public Optional<Campaign> tryLockCampaign(String id) {
        return selectCampaign(id, " FOR UPDATE SKIP LOCKED");
    }

    private Optional<Campaign> selectCampaign(String id, String lock) {
        return db.query("SELECT * FROM campaigns WHERE id = :id" + lock, Map.of("id", id), CAMPAIGN).stream().findFirst();
    }

    @Override
    public List<String> unfinishedCampaigns() {
        return db.queryForList("SELECT id FROM campaigns WHERE status <> 'COMPLETED' ORDER BY created_at",
                Map.of(), String.class);
    }

    @Override
    public void save(Campaign campaign) {
        db.update("""
                UPDATE campaigns SET status = :status, base_succeeded = :baseSucceeded, base_failed = :baseFailed
                WHERE id = :id
                """, params(campaign));
    }

    @Override
    public List<StoredDevice> lockUpgrades(String deviceId) {
        return db.query("SELECT * FROM device_upgrades WHERE device_id = :device ORDER BY campaign_id FOR UPDATE",
                Map.of("device", deviceId), (rs, i) -> new StoredDevice(rs.getString("campaign_id"), UPGRADE.mapRow(rs, i)));
    }

    @Override
    public List<DeviceUpgrade> lockInState(String campaignId, DeviceState state, long since, int limit) {
        var candidates = db.queryForList("""
                SELECT device_id FROM device_upgrades
                WHERE campaign_id = :campaign AND state = :state AND state_since <= :since
                ORDER BY attempts, device_id LIMIT :limit
                """, Map.of("campaign", campaignId, "state", state.name(), "since", since, "limit", limit), String.class);
        return lock(campaignId, candidates, d -> d.state() == state && d.stateSince() <= since);
    }

    @Override
    public List<DeviceUpgrade> lockReady(String campaignId, long now, int limit) {
        var candidates = db.queryForList("""
                SELECT device_id FROM device_upgrades u
                WHERE campaign_id = :campaign AND state = 'PENDING' AND not_before <= :now
                    AND EXISTS (SELECT 1 FROM devices d
                                WHERE d.device_id = u.device_id AND d.active_campaign_id = u.campaign_id)
                ORDER BY attempts, device_id LIMIT :limit
                """, Map.of("campaign", campaignId, "now", now, "limit", limit), String.class);
        return lock(campaignId, candidates, d -> d.state() == DeviceState.PENDING && d.notBefore() <= now);
    }

    /**
     * Locks the candidates by primary key and drops those that changed since they were selected.
     * Locking in the selecting query would lock index entries before rows, the opposite order to an
     * update of the state: a deadlock with every callback that arrives at the wrong moment.
     */
    private List<DeviceUpgrade> lock(String campaignId, List<String> deviceIds, Predicate<DeviceUpgrade> stillMatches) {
        var out = new ArrayList<DeviceUpgrade>();
        for (List<String> ids : chunks(deviceIds)) {
            db.query("SELECT * FROM device_upgrades WHERE campaign_id = :campaign AND device_id IN (:ids) FOR UPDATE",
                    Map.of("campaign", campaignId, "ids", ids), UPGRADE).stream().filter(stillMatches).forEach(out::add);
        }
        return out;
    }

    @Override
    public void save(String campaignId, List<DeviceUpgrade> devices) {
        db.batchUpdate("""
                UPDATE device_upgrades SET state = :state, command_key = :key, attempts = :attempts,
                    state_since = :since, not_before = :notBefore, reason = :reason, fault_code = :fault
                WHERE campaign_id = :campaign AND device_id = :device
                """, params(campaignId, devices));
    }

    @Override
    public Map<DeviceState, Long> counts(String campaignId) {
        var out = new EnumMap<DeviceState, Long>(DeviceState.class);
        db.query("SELECT state, COUNT(*) FROM device_upgrades WHERE campaign_id = :id GROUP BY state",
                Map.of("id", campaignId), rs -> { out.put(DeviceState.valueOf(rs.getString(1)), rs.getLong(2)); });
        return out;
    }

    @Override
    public Map<String, Long> failureReasons(String campaignId) {
        var out = new TreeMap<String, Long>();
        db.query("""
                SELECT reason, COUNT(*) FROM device_upgrades
                WHERE campaign_id = :id AND state IN ('FAILED', 'TIMED_OUT', 'UNREACHABLE') AND reason IS NOT NULL
                GROUP BY reason
                """, Map.of("id", campaignId), rs -> { out.put(rs.getString(1), rs.getLong(2)); });
        return out;
    }

    @Override
    public List<String> register(Map<String, String> versionByDevice, String source, long now) {
        var added = new ArrayList<String>();
        for (List<String> ids : chunks(new TreeSet<>(versionByDevice.keySet()))) {
            var known = new HashSet<>(db.queryForList(
                    "SELECT device_id FROM devices WHERE device_id IN (:ids) AND firmware_version IS NOT NULL",
                    Map.of("ids", ids), String.class));
            var unknown = ids.stream().filter(id -> !known.contains(id)).toList();
            if (unknown.isEmpty()) continue;
            db.batchUpdate("INSERT IGNORE INTO devices (device_id) VALUES (:id)",
                    unknown.stream().map(id -> new MapSqlParameterSource("id", id)).toArray(SqlParameterSource[]::new));
            // Whoever locks the row while it has no version is the one that records it.
            var mine = db.queryForList(
                    "SELECT device_id FROM devices WHERE device_id IN (:ids) AND firmware_version IS NULL ORDER BY device_id FOR UPDATE",
                    Map.of("ids", unknown), String.class);
            saveVersions(mine.stream().map(id -> version(id, versionByDevice.get(id), null, source, now)).toList());
            added.addAll(mine);
        }
        return added;
    }

    @Override
    public List<String> claim(String campaignId, Collection<String> deviceIds) {
        for (List<String> ids : chunks(deviceIds)) {
            db.update("UPDATE devices SET active_campaign_id = :campaign WHERE device_id IN (:ids) AND active_campaign_id IS NULL",
                    Map.of("campaign", campaignId, "ids", ids));
        }
        return db.queryForList("SELECT device_id FROM devices WHERE active_campaign_id = :campaign ORDER BY device_id",
                Map.of("campaign", campaignId), String.class);
    }

    @Override
    public void release(String campaignId, Collection<String> deviceIds) {
        for (List<String> ids : chunks(deviceIds)) {
            db.update("UPDATE devices SET active_campaign_id = NULL WHERE device_id IN (:ids) AND active_campaign_id = :campaign",
                    Map.of("campaign", campaignId, "ids", ids));
        }
    }

    @Override
    public KnownVersion seen(String deviceId, long now) {
        var params = Map.of("id", deviceId, "now", now);
        db.update("INSERT INTO devices (device_id, last_seen_at) VALUES (:id, :now) ON DUPLICATE KEY UPDATE last_seen_at = :now",
                params);
        return db.queryForObject("SELECT firmware_version, previous_version, version_changed_at FROM devices WHERE device_id = :id",
                params, (rs, i) -> new KnownVersion(rs.getString(1), rs.getString(2), rs.getObject(3, Long.class)));
    }

    @Override
    public void saveVersion(String deviceId, String version, String previousVersion, String source, long now) {
        saveVersions(List.of(version(deviceId, version, previousVersion, source, now)));
    }

    private void saveVersions(List<MapSqlParameterSource> versions) {
        if (versions.isEmpty()) return;
        var batch = versions.toArray(SqlParameterSource[]::new);
        db.batchUpdate("""
                UPDATE devices SET firmware_version = :version, previous_version = :previous, version_changed_at = :now
                WHERE device_id = :device
                """, batch);
        db.batchUpdate("""
                INSERT INTO device_version_history (device_id, firmware_version, previous_version, source, changed_at)
                VALUES (:device, :version, :previous, :source, :now)
                """, batch);
    }

    @Override
    public void publish(List<? extends Event> events) {
        if (events.isEmpty()) return;
        long now = System.currentTimeMillis();
        db.batchUpdate("INSERT INTO outbox (topic, msg_key, payload, created_at) VALUES (:topic, :key, :payload, :now)",
                events.stream().map(e -> new MapSqlParameterSource("topic", e.topic()).addValue("key", e.key())
                        .addValue("payload", write(e)).addValue("now", now)).toArray(SqlParameterSource[]::new));
    }

    private String write(Event event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Event is not serialisable: " + event, e);
        }
    }

    private static MapSqlParameterSource version(String device, String version, String previous, String source, long now) {
        return new MapSqlParameterSource("device", device).addValue("version", version).addValue("previous", previous)
                .addValue("source", source).addValue("now", now);
    }

    private static MapSqlParameterSource params(Campaign c) {
        var r = c.request();
        return new MapSqlParameterSource("id", c.id()).addValue("target", r.targetVersion()).addValue("image", r.imageUrl())
                .addValue("current", r.deviceFilter().currentVersion()).addValue("max", r.maxConcurrent())
                .addValue("threshold", r.failureThresholdPercent()).addValue("status", c.status().name())
                .addValue("baseSucceeded", c.baseSucceeded()).addValue("baseFailed", c.baseFailed())
                .addValue("created", c.createdAt());
    }

    private static SqlParameterSource[] params(String campaignId, List<DeviceUpgrade> devices) {
        return devices.stream().map(d -> new MapSqlParameterSource("campaign", campaignId).addValue("device", d.deviceId())
                .addValue("state", d.state().name()).addValue("key", d.commandKey()).addValue("attempts", d.attempts())
                .addValue("since", d.stateSince()).addValue("notBefore", d.notBefore()).addValue("reason", d.reason())
                .addValue("fault", d.faultCode())).toArray(SqlParameterSource[]::new);
    }

    private static List<List<String>> chunks(Collection<String> ids) {
        var list = List.copyOf(ids);
        var out = new ArrayList<List<String>>();
        for (int i = 0; i < list.size(); i += CHUNK) out.add(list.subList(i, Math.min(list.size(), i + CHUNK)));
        return out;
    }
}
