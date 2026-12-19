package com.example.fwc.core;

import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.*;
import java.util.stream.Collectors;

/** Live state in this JVM only. Used by the unit tests and for single-instance runs. */
public class InMemoryLiveState implements LiveState {
    private final Map<String, Campaign> campaigns = new LinkedHashMap<>();
    private final Map<String, Map<String, DeviceUpgrade>> devices = new HashMap<>();
    private boolean loaded;
    private boolean dirty;

    @Override public boolean isClean() { return loaded && !dirty; }

    @Override
    public void reload(List<Campaign> storedCampaigns, List<StoredDevice> storedDevices) {
        campaigns.clear();
        devices.clear();
        storedCampaigns.stream().sorted(Comparator.comparingLong(Campaign::createdAt)).forEach(c -> {
            campaigns.put(c.id(), c);
            devices.put(c.id(), new LinkedHashMap<>());
        });
        storedDevices.forEach(s -> devices.get(s.campaignId()).put(s.device().deviceId(), s.device()));
        loaded = true;
        dirty = false;
    }

    @Override public void markDirty() { dirty = true; }
    @Override public void markClean() { dirty = false; }
    @Override public List<Campaign> campaigns() { return List.copyOf(campaigns.values()); }
    @Override public Campaign campaign(String id) { return campaigns.get(id); }

    @Override
    public Collection<DeviceUpgrade> devices(String campaignId) {
        return List.copyOf(devices.getOrDefault(campaignId, Map.of()).values());
    }

    @Override
    public DeviceUpgrade device(String campaignId, String deviceId) {
        return devices.getOrDefault(campaignId, Map.of()).get(deviceId);
    }

    @Override
    public Map<DeviceState, Long> counts(String campaignId) {
        return devices.getOrDefault(campaignId, Map.of()).values().stream()
                .collect(Collectors.groupingBy(DeviceUpgrade::state, () -> new EnumMap<>(DeviceState.class),
                        Collectors.counting()));
    }

    @Override public void put(Campaign c) { campaigns.put(c.id(), c); }

    @Override
    public void put(String campaignId, DeviceUpgrade d) {
        devices.get(campaignId).put(d.deviceId(), d);
    }

    @Override
    public void create(Campaign c, List<DeviceUpgrade> targets) {
        campaigns.put(c.id(), c);
        var map = new LinkedHashMap<String, DeviceUpgrade>();
        targets.forEach(d -> map.put(d.deviceId(), d));
        devices.put(c.id(), map);
    }
}
