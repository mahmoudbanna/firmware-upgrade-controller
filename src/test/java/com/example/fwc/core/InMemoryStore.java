package com.example.fwc.core;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Test double: keeps rows in maps, one transaction at a time, without rollback. */
class InMemoryStore implements CampaignStore {
    final List<Event> events = new ArrayList<>();
    final Map<String, KnownVersion> versions = new TreeMap<>();
    private final Map<String, Campaign> campaigns = new LinkedHashMap<>();
    private final Map<String, Map<String, DeviceUpgrade>> upgrades = new LinkedHashMap<>();
    private final Map<String, String> claims = new HashMap<>();

    @Override public synchronized <T> T transaction(Supplier<T> work) { return work.get(); }

    @Override
    public void create(Campaign campaign, List<DeviceUpgrade> devices) {
        campaigns.put(campaign.id(), campaign);
        upgrades.put(campaign.id(), new TreeMap<>());
        save(campaign.id(), devices);
    }

    @Override public Optional<Campaign> campaign(String id) { return Optional.ofNullable(campaigns.get(id)); }
    @Override public Optional<Campaign> lockCampaign(String id) { return campaign(id); }
    @Override public Optional<Campaign> tryLockCampaign(String id) { return campaign(id); }
    @Override public void save(Campaign campaign) { campaigns.put(campaign.id(), campaign); }

    @Override
    public List<String> unfinishedCampaigns() {
        return campaigns.values().stream().filter(c -> c.status() != Model.CampaignStatus.COMPLETED).map(Campaign::id).toList();
    }

    @Override
    public List<StoredDevice> lockUpgrades(String deviceId) {
        return upgrades.entrySet().stream().filter(e -> e.getValue().containsKey(deviceId))
                .map(e -> new StoredDevice(e.getKey(), e.getValue().get(deviceId))).toList();
    }

    @Override
    public List<DeviceUpgrade> lockInState(String campaignId, DeviceState state, long since, int limit) {
        return select(campaignId, d -> d.state() == state && d.stateSince() <= since, limit);
    }

    @Override
    public List<DeviceUpgrade> lockReady(String campaignId, long now, int limit) {
        return select(campaignId, d -> d.state() == DeviceState.PENDING && d.notBefore() <= now
                && campaignId.equals(claims.get(d.deviceId())), limit);
    }

    private List<DeviceUpgrade> select(String campaignId, Predicate<DeviceUpgrade> filter, int limit) {
        return upgrades.get(campaignId).values().stream().filter(filter)
                .sorted(Comparator.comparingInt(DeviceUpgrade::attempts).thenComparing(DeviceUpgrade::deviceId))
                .limit(limit).toList();
    }

    @Override
    public void save(String campaignId, List<DeviceUpgrade> devices) {
        devices.forEach(d -> upgrades.get(campaignId).put(d.deviceId(), d));
    }

    @Override
    public Map<DeviceState, Long> counts(String campaignId) {
        return upgrades.get(campaignId).values().stream()
                .collect(Collectors.groupingBy(DeviceUpgrade::state, Collectors.counting()));
    }

    @Override
    public Map<String, Long> failureReasons(String campaignId) {
        return upgrades.get(campaignId).values().stream()
                .filter(d -> d.state().terminal() && d.state() != DeviceState.SUCCEEDED)
                .collect(Collectors.groupingBy(DeviceUpgrade::reason, TreeMap::new, Collectors.counting()));
    }

    @Override
    public List<String> register(Map<String, String> versionByDevice, String source, long now) {
        var added = versionByDevice.keySet().stream().filter(id -> !versions.containsKey(id)).sorted().toList();
        added.forEach(id -> versions.put(id, new KnownVersion(versionByDevice.get(id), null, now)));
        return added;
    }

    @Override
    public List<String> claim(String campaignId, Collection<String> deviceIds) {
        return deviceIds.stream().filter(id -> claims.putIfAbsent(id, campaignId) == null).sorted().toList();
    }

    @Override
    public void release(String campaignId, Collection<String> deviceIds) {
        deviceIds.forEach(id -> claims.remove(id, campaignId));
    }

    @Override
    public KnownVersion seen(String deviceId, long now) {
        return versions.computeIfAbsent(deviceId, id -> new KnownVersion(null, null, null));
    }

    @Override
    public void saveVersion(String deviceId, String version, String previousVersion, String source, long now) {
        versions.put(deviceId, new KnownVersion(version, previousVersion, now));
    }

    @Override public void publish(List<? extends Event> published) { events.addAll(published); }
}
