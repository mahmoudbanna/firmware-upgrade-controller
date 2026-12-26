package com.example.fwc.core;

import static com.example.fwc.core.DeviceState.*;

import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.Event.*;
import com.example.fwc.core.Model.*;
import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The state machine and scheduling rules. Safe to run in any number of instances at once: every
 * operation is one {@link CampaignStore} transaction that locks only the rows it changes.
 * <ul>
 *   <li>Device callbacks lock that device's rows, so callbacks from different devices run in
 *       parallel and duplicates of one callback run one after the other.</li>
 *   <li>{@link #tick(String)}, pause and resume lock the campaign, so campaigns are scheduled in
 *       parallel but one campaign by one instance at a time. Only a tick adds devices in flight,
 *       which keeps {@code maxConcurrent} exact.</li>
 * </ul>
 * No network I/O to devices happens here.
 */
public class CampaignEngine {
    private static final Logger log = LoggerFactory.getLogger(CampaignEngine.class);
    /** Most devices moved by one tick of a campaign, to keep transactions short. */
    private static final int BATCH = 500;
    /** Informs can arrive late and twice: the previous version, reported this soon after a change, is stale. */
    private static final long STALE_VERSION_MS = 60_000;

    private final CampaignStore store;
    private final Settings settings;
    private final Clock clock;

    public CampaignEngine(CampaignStore store, Settings settings, Clock clock) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * Starts a RUNNING campaign over {@code eligibleIds} and publishes it. Devices claimed by another
     * unfinished campaign are left out, so no device runs two upgrades at once.
     *
     * @param eligibleIds devices matching the request's filter; duplicates are ignored
     * @throws IllegalArgumentException if no device is left
     */
    public CampaignView create(CampaignRequest request, List<String> eligibleIds) {
        // Sorted: concurrent creates claim devices in the same order.
        var ids = new TreeSet<>(eligibleIds);
        register(ids.stream().collect(Collectors.toMap(id -> id, id -> request.deviceFilter().currentVersion())),
                "CAMPAIGN");
        var view = store.transaction(() -> {
            long now = clock.millis();
            String id = UUID.randomUUID().toString();
            var targets = store.claim(id, ids).stream()
                    .map(device -> new DeviceUpgrade(device, PENDING, null, 0, now, 0, null, null))
                    .toList();
            if (targets.isEmpty()) throw new IllegalArgumentException("No eligible devices");

            var campaign = new Campaign(id, request, CampaignStatus.RUNNING, 0, 0, now);
            store.create(campaign, targets);
            store.publish(List.of(CampaignEvent.created(campaign, targets.size())));
            return viewOf(campaign);
        });
        log.info("Campaign created: campaign={} from={} to={} devices={} busyElsewhere={} maxConcurrent={} failureThreshold={}%",
                view.id(), request.deviceFilter().currentVersion(), request.targetVersion(), view.total(),
                ids.size() - view.total(), request.maxConcurrent(), request.failureThresholdPercent());
        return view;
    }

    /** Adds devices the system has not heard from yet, with the version the inventory reports. */
    public int register(Map<String, String> versionByDevice, String source) {
        int added = store.transaction(() -> {
            long now = clock.millis();
            var fresh = store.register(versionByDevice, source, now);
            store.publish(fresh.stream()
                    .map(id -> VersionEvent.of(id, versionByDevice.get(id), null, source, now)).toList());
            return fresh.size();
        });
        if (added > 0) log.info("Devices registered: count={} source={}", added, source);
        return added;
    }

    /** Campaigns that still need ticks. */
    public List<String> unfinishedCampaigns() {
        return store.unfinishedCampaigns();
    }

    /** Ticks every unfinished campaign once. */
    public List<String> tick() {
        return unfinishedCampaigns().stream().flatMap(id -> tick(id).stream()).toList();
    }

    /**
     * Loads the campaign from the store, applies timeouts, halts or completes it, and fills its free
     * slots with available devices. Does nothing if another instance is working on this campaign.
     *
     * @return the devices to nudge
     */
    public List<String> tick(String id) {
        return store.transaction(() -> {
            var campaign = store.tryLockCampaign(id).orElse(null);
            if (campaign == null || campaign.status() == CampaignStatus.COMPLETED) return List.<String>of();
            long now = clock.millis();
            expire(campaign, now);
            campaign = evaluate(campaign);
            if (campaign.status() != CampaignStatus.RUNNING) return List.<String>of();

            var counts = store.counts(id);
            long inFlight = Arrays.stream(DeviceState.values()).filter(DeviceState::inFlight)
                    .mapToLong(s -> count(counts, s)).sum();
            long free = campaign.request().maxConcurrent() - inFlight;
            if (free <= 0 || count(counts, PENDING) == 0) return List.<String>of();

            var moves = new Moves(campaign);
            for (DeviceUpgrade d : store.lockReady(id, now, (int) Math.min(free, BATCH))) {
                moves.add(d, NOTIFIED, null, d.commandKey(), d.attempts() + 1, 0);
            }
            moves.apply();
            if (!moves.after.isEmpty()) {
                log.info("Dispatch: campaign={} notified={} inFlight={}/{} pending={}", id, moves.after.size(),
                        inFlight + moves.after.size(), campaign.request().maxConcurrent(),
                        count(counts, PENDING) - moves.after.size());
            }
            return moves.after.stream().map(DeviceUpgrade::deviceId).toList();
        });
    }

    private void expire(Campaign c, long now) {
        var moves = new Moves(c);
        // Safe to retry: a nudge has no side effect on the device.
        for (DeviceUpgrade d : store.lockInState(c.id(), NOTIFIED, now - settings.nudgeTimeout().toMillis(), BATCH)) {
            if (d.attempts() >= settings.maxNudgeAttempts()) {
                moves.add(d, UNREACHABLE, "NO_CONTACT");
            } else {
                long notBefore = now + settings.retryBackoff().toMillis() * d.attempts();
                moves.add(d, PENDING, null, d.commandKey(), d.attempts(), notBefore);
            }
        }
        // Not safe to retry: the device may already be flashing, so never re-send Download.
        for (DeviceUpgrade d : store.lockInState(c.id(), DOWNLOAD_SENT, now - settings.ackTimeout().toMillis(), BATCH)) {
            moves.add(d, UPGRADING, "ACK_MISSING");
        }
        for (DeviceUpgrade d : store.lockInState(c.id(), UPGRADING, now - settings.upgradeTimeout().toMillis(), BATCH)) {
            moves.add(d, TIMED_OUT, "UPGRADE_TIMEOUT");
        }
        moves.apply();
        if (!moves.after.isEmpty()) {
            log.info("Timeouts: campaign={} {}", c.id(), moves.after.stream()
                    .collect(Collectors.groupingBy(DeviceUpgrade::state, TreeMap::new, Collectors.counting())));
        }
    }

    /**
     * Handles an inform from a device. Records the version it reports, then uses it, in this order, as:
     * <ol>
     *   <li>a TransferComplete, matched to the campaign by command key (duplicates are ignored);</li>
     *   <li>evidence of the outcome: the target version means SUCCEEDED, even without
     *       TransferComplete; a {@code BOOT} on another version after a Download means FAILED;</li>
     *   <li>the answer to a nudge: a NOTIFIED device in a RUNNING campaign gets a Download.</li>
     * </ol>
     * Devices in no campaign get an empty command list.
     *
     * @return the commands for the device: at most one Download
     */
    public InformResponse inform(String deviceId, Inform in) {
        var failed = new HashSet<String>();
        var response = store.transaction(() -> {
            failed.clear();
            var commands = new ArrayList<Command>();
            var upgrades = store.lockUpgrades(deviceId);
            trackVersion(deviceId, in);
            for (StoredDevice stored : upgrades) {
                String id = stored.campaignId();
                var d = stored.device();
                boolean reported = in.transferComplete() != null && d.commandKey() != null
                        && d.commandKey().equals(in.transferComplete().commandKey());
                if (!reported && closed(d)) continue;
                var campaign = store.campaign(id).orElseThrow();
                var request = campaign.request();
                var moves = new Moves(campaign);

                if (reported) d = transferComplete(moves, d, in.firmwareVersion(), in.transferComplete());
                if (closed(d)) {
                    // Outcome already known.
                } else if (request.targetVersion().equals(in.firmwareVersion())) {
                    // The reported version is evidence even without TransferComplete.
                    moves.add(d, SUCCEEDED, d.commandKey() == null ? "ALREADY_ON_TARGET" : "VERSION_CONFIRMED");
                } else if ("BOOT".equals(in.event()) && (d.state() == DOWNLOAD_SENT || d.state() == UPGRADING)) {
                    // Only BOOT counts: delayed duplicates of earlier informs still carry the old version.
                    moves.add(d, FAILED, "BOOTED_OLD_VERSION");
                } else if (d.state() == NOTIFIED && campaign.status() == CampaignStatus.RUNNING) {
                    String key = UUID.randomUUID().toString();
                    moves.add(d, DOWNLOAD_SENT, null, key, d.attempts(), 0);
                    commands.add(new Command("DOWNLOAD", key, request.imageUrl(), request.targetVersion()));
                }
                moves.apply();
                if (moves.failed()) failed.add(id);
            }
            return new InformResponse(commands);
        });
        evaluateAll(failed);
        return response;
    }

    /** Nothing this device sends without a matching command key can change its outcome any more. */
    private static boolean closed(DeviceUpgrade d) {
        return d.state() == SUCCEEDED || d.state() == FAILED;
    }

    /** @return the device as it is after the report */
    private DeviceUpgrade transferComplete(Moves moves, DeviceUpgrade d, String version, TransferComplete tc) {
        boolean ok = tc.faultCode() == 0 && moves.campaign.request().targetVersion().equals(version);
        String reason = ok ? null : tc.faultCode() != 0 ? "FAULT_" + tc.faultCode() : "VERSION_MISMATCH";
        if (d.state().canMoveTo(ok ? SUCCEEDED : FAILED)) {
            return moves.add(withFault(d, tc.faultCode()), ok ? SUCCEEDED : FAILED, reason);
        }
        if (d.state() == FAILED && d.faultCode() == null && tc.faultCode() != 0) {
            // Late report after BOOT already failed the device: keep the state, record the cause.
            store.save(moves.campaign.id(), List.of(new DeviceUpgrade(d.deviceId(), FAILED, d.commandKey(),
                    d.attempts(), d.stateSince(), 0, reason, tc.faultCode())));
            log.info("Late fault report: campaign={} device={} reason={}", moves.campaign.id(), d.deviceId(), reason);
        } // anything else is a duplicate
        return d;
    }

    private void trackVersion(String deviceId, Inform in) {
        long now = clock.millis();
        var known = store.seen(deviceId, now);
        String version = in.firmwareVersion();
        if (version == null || version.isBlank() || version.equals(known.version())) return;
        // A delayed duplicate of an inform sent before the upgrade; a real rollback arrives as BOOT.
        if (version.equals(known.previousVersion()) && !"BOOT".equals(in.event())
                && now - known.changedAt() < STALE_VERSION_MS) {
            log.debug("Stale version ignored: device={} reported={} known={}", deviceId, version, known.version());
            return;
        }
        String source = in.event() == null ? "INFORM" : in.event();
        store.saveVersion(deviceId, version, known.version(), source, now);
        store.publish(List.of(VersionEvent.of(deviceId, version, known.version(), source, now)));
        log.info("Device version: device={} from={} to={} source={}", deviceId, known.version(), version, source);
    }

    /**
     * Handles the device's answer to a Download. ACCEPTED moves it to UPGRADING; REJECTED fails it,
     * except {@code BUSY}, which is ignored and left to the ack timeout. Responses with an unknown or
     * old command key, and duplicates, change nothing.
     */
    public void commandResponse(String deviceId, CommandResponse response) {
        var failed = new HashSet<String>();
        store.transaction(() -> {
            failed.clear();
            for (StoredDevice stored : store.lockUpgrades(deviceId)) {
                var d = stored.device();
                if (d.commandKey() == null || !d.commandKey().equals(response.commandKey())) continue;
                var moves = new Moves(store.campaign(stored.campaignId()).orElseThrow());
                if ("ACCEPTED".equals(response.status())) {
                    if (d.state() == DOWNLOAD_SENT) moves.add(d, UPGRADING, null);
                } else if ("REJECTED".equals(response.status()) && !"BUSY".equals(response.reason())
                        && d.state().canMoveTo(FAILED)) {
                    moves.add(d, FAILED, "REJECTED_" + response.reason());
                }
                moves.apply();
                if (moves.failed()) failed.add(stored.campaignId());
            }
            return null;
        });
        evaluateAll(failed);
    }

    /**
     * Stops dispatching new devices. Nudged devices go back to PENDING; started upgrades finish.
     *
     * @throws NoSuchElementException if the campaign does not exist
     * @throws IllegalStateException if it is not RUNNING
     */
    public CampaignView pause(String id) {
        return store.transaction(() -> viewOf(stop(require(id, CampaignStatus.RUNNING), CampaignStatus.PAUSED)));
    }

    /**
     * Sets a PAUSED or HALTED campaign RUNNING again. After a halt the failure rate starts again
     * from the current outcomes, so the campaign is not halted again by the same failures.
     *
     * @throws NoSuchElementException if the campaign does not exist
     * @throws IllegalStateException if it is neither PAUSED nor HALTED
     */
    public CampaignView resume(String id) {
        return store.transaction(() -> {
            var c = require(id, CampaignStatus.PAUSED, CampaignStatus.HALTED);
            var next = c;
            if (c.status() == CampaignStatus.HALTED) {
                var counts = store.counts(id);
                next = new Campaign(id, c.request(), c.status(), (int) count(counts, SUCCEEDED),
                        (int) failures(counts), c.createdAt());
            }
            return viewOf(evaluate(changeStatus(next, CampaignStatus.RUNNING)));
        });
    }

    /**
     * Current status, counts per state, failure rate and failure reasons.
     *
     * @throws NoSuchElementException if the campaign does not exist
     */
    public CampaignView view(String id) {
        return viewOf(store.campaign(id).orElseThrow(() -> unknown(id)));
    }

    private CampaignView viewOf(Campaign c) {
        var stored = store.counts(c.id());
        var counts = new EnumMap<DeviceState, Long>(DeviceState.class);
        for (DeviceState s : DeviceState.values()) counts.put(s, count(stored, s));
        int total = (int) counts.values().stream().mapToLong(Long::longValue).sum();
        return new CampaignView(c.id(), c.status(), total, counts, failureRate(stored), store.failureReasons(c.id()));
    }

    /** (FAILED + TIMED_OUT) / (SUCCEEDED + FAILED + TIMED_OUT), in percent; 0 without outcomes. */
    public static double failureRate(Map<DeviceState, Long> counts) {
        long done = count(counts, SUCCEEDED) + failures(counts);
        return done == 0 ? 0 : 100.0 * failures(counts) / done;
    }

    /**
     * Checks the failure threshold right after a failure, so a bad image stops without waiting for
     * the next tick. A tick makes the same checks, so an error here is not lost and must not fail
     * the device's request, which is already committed.
     */
    private void evaluateAll(Set<String> campaignIds) {
        for (String id : campaignIds) {
            try {
                store.transaction(() -> store.lockCampaign(id).map(this::evaluate));
            } catch (RuntimeException e) {
                log.warn("Threshold check failed, left to the next tick: campaign={}", id, e);
            }
        }
    }

    /** Halts on the failure threshold, completes when nothing is left to do. The campaign must be locked. */
    private Campaign evaluate(Campaign c) {
        if (c.status() == CampaignStatus.COMPLETED) return c;
        var counts = store.counts(c.id());
        long failed = Math.max(0, failures(counts) - c.baseFailed());
        long sample = failed + Math.max(0, count(counts, SUCCEEDED) - c.baseSucceeded());
        long open = Arrays.stream(DeviceState.values()).filter(s -> !s.terminal()).mapToLong(s -> count(counts, s)).sum();
        if (c.status() == CampaignStatus.RUNNING && sample >= settings.minSampleSize()
                && 100.0 * failed / sample > c.request().failureThresholdPercent()) {
            log.warn("Failure threshold exceeded: campaign={} failed={} of={} threshold={}%", c.id(), failed, sample,
                    c.request().failureThresholdPercent());
            return stop(c, CampaignStatus.HALTED);
        }
        return open == 0 ? changeStatus(c, CampaignStatus.COMPLETED) : c;
    }

    /** Stops new work. Nudged devices go back to PENDING; started upgrades run to their outcome. */
    private Campaign stop(Campaign c, CampaignStatus status) {
        var stopped = changeStatus(c, status);
        var moves = new Moves(stopped);
        for (DeviceUpgrade d : store.lockInState(c.id(), NOTIFIED, Long.MAX_VALUE, Integer.MAX_VALUE)) {
            moves.add(d, PENDING, null, d.commandKey(), d.attempts() - 1, 0);
        }
        moves.apply();
        return stopped;
    }

    private Campaign changeStatus(Campaign c, CampaignStatus status) {
        var next = c.withStatus(status);
        store.save(next);
        int total = (int) store.counts(c.id()).values().stream().mapToLong(Long::longValue).sum();
        store.publish(List.of(CampaignEvent.statusChanged(next, c.status(), total, clock.millis())));
        log.info("Campaign status: campaign={} from={} to={}", c.id(), c.status(), status);
        return next;
    }

    // UNREACHABLE is excluded: those devices never received the image, so it says nothing about it.
    private static long failures(Map<DeviceState, Long> counts) {
        return count(counts, FAILED) + count(counts, TIMED_OUT);
    }

    private static long count(Map<DeviceState, Long> counts, DeviceState s) {
        return counts.getOrDefault(s, 0L);
    }

    private Campaign require(String id, CampaignStatus... allowed) {
        var c = store.lockCampaign(id).orElseThrow(() -> unknown(id));
        if (!List.of(allowed).contains(c.status())) throw new IllegalStateException("Campaign is " + c.status());
        return c;
    }

    private static NoSuchElementException unknown(String id) {
        return new NoSuchElementException("Unknown campaign " + id);
    }

    private static DeviceUpgrade withFault(DeviceUpgrade d, int faultCode) {
        return new DeviceUpgrade(d.deviceId(), d.state(), d.commandKey(), d.attempts(),
                d.stateSince(), d.notBefore(), d.reason(), faultCode);
    }

    /** State changes of one campaign's devices, written together with their events. */
    private class Moves {
        final Campaign campaign;
        final List<DeviceUpgrade> after = new ArrayList<>();
        private final List<DeviceEvent> events = new ArrayList<>();

        Moves(Campaign campaign) {
            this.campaign = campaign;
        }

        DeviceUpgrade add(DeviceUpgrade d, DeviceState to, String reason) {
            return add(d, to, reason, d.commandKey(), d.attempts(), 0);
        }

        DeviceUpgrade add(DeviceUpgrade d, DeviceState to, String reason, String commandKey, int attempts, long notBefore) {
            if (!d.state().canMoveTo(to)) throw new IllegalStateException(d.state() + " -> " + to);
            var next = new DeviceUpgrade(d.deviceId(), to, commandKey, attempts, clock.millis(), notBefore, reason,
                    d.faultCode());
            after.add(next);
            events.add(DeviceEvent.of(campaign, d, next));
            return next;
        }

        boolean failed() {
            return after.stream().anyMatch(d -> d.state() == FAILED);
        }

        /** Writes the changes. Devices that are done with the campaign become free for others. */
        void apply() {
            if (after.isEmpty()) return;
            store.save(campaign.id(), after);
            var done = after.stream().filter(d -> d.state().terminal()).map(DeviceUpgrade::deviceId).toList();
            if (!done.isEmpty()) store.release(campaign.id(), done);
            store.publish(events);
            for (DeviceEvent e : events) {
                log.info("Device state: campaign={} device={} from={} to={} reason={} attempts={} afterMs={}",
                        e.campaignId(), e.deviceId(), e.fromState(), e.toState(), e.reason(), e.attempts(), e.durationMs());
            }
        }
    }
}
