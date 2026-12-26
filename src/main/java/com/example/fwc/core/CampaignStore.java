package com.example.fwc.core;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The database behind the engine: the only copy of campaign and device state, shared by every API
 * and scheduler instance. Methods named {@code lock...} hold their rows until the surrounding
 * {@link #transaction} ends, which is what lets instances work in parallel without racing: two
 * operations wait for each other only when they touch the same device or the same campaign.
 *
 * <p>Lock order, to keep deadlocks rare: campaign, then its device upgrades, then the device.
 */
public interface CampaignStore {
    /** A stored device upgrade together with the campaign it belongs to. */
    record StoredDevice(String campaignId, DeviceUpgrade device) {}

    /** The version a device last reported. Null fields: not known yet. */
    record KnownVersion(String version, String previousVersion, Long changedAt) {}

    /**
     * Runs {@code work} in one transaction. It is retried from the start if the database picks it as
     * a deadlock victim, so it must have no side effects outside this store.
     */
    <T> T transaction(Supplier<T> work);

    // Campaigns

    /** Inserts a campaign and its devices. */
    void create(Campaign campaign, List<DeviceUpgrade> devices);

    Optional<Campaign> campaign(String id);

    /** Waits for the campaign's row lock. Empty if the campaign does not exist. */
    Optional<Campaign> lockCampaign(String id);

    /** Like {@link #lockCampaign} but empty at once when another transaction holds the lock. */
    Optional<Campaign> tryLockCampaign(String id);

    /** IDs of all campaigns that are not COMPLETED, oldest first. */
    List<String> unfinishedCampaigns();

    void save(Campaign campaign);

    // Devices in a campaign

    /** Locks the device's upgrades in every campaign it was ever in. */
    List<StoredDevice> lockUpgrades(String deviceId);

    /** Locks up to {@code limit} devices that have been in {@code state} since {@code since} or longer. */
    List<DeviceUpgrade> lockInState(String campaignId, DeviceState state, long since, int limit);

    /**
     * Locks up to {@code limit} PENDING devices that may be dispatched: retry backoff over and
     * claimed by this campaign. Picks those with the fewest attempts first, then by device ID.
     */
    List<DeviceUpgrade> lockReady(String campaignId, long now, int limit);

    void save(String campaignId, List<DeviceUpgrade> devices);

    /** Number of devices per state; states with no devices may be missing. */
    Map<DeviceState, Long> counts(String campaignId);

    /** Number of FAILED, TIMED_OUT and UNREACHABLE devices per reason. */
    Map<String, Long> failureReasons(String campaignId);

    // The fleet

    /**
     * Adds devices that are not known yet, or whose version is not.
     *
     * @return the devices whose version was recorded by this call
     */
    List<String> register(Map<String, String> versionByDevice, String source, long now);

    /**
     * Claims every free device for the campaign. A device has at most one claim, so it is never
     * upgraded by two campaigns at once.
     *
     * @return the devices that are now claimed; the others belong to another campaign
     */
    List<String> claim(String campaignId, Collection<String> deviceIds);

    /** Gives up the campaign's claim on these devices. */
    void release(String campaignId, Collection<String> deviceIds);

    /** Locks the device, adding it if unknown, and records that it was just heard from. */
    KnownVersion seen(String deviceId, long now);

    /** Sets the device's version and adds it to its version history. */
    void saveVersion(String deviceId, String version, String previousVersion, String source, long now);

    /** Stores events with this transaction. They are delivered to Kafka after it commits. */
    void publish(List<? extends Event> events);
}
