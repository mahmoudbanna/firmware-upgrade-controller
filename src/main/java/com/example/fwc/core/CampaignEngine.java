package com.example.fwc.core;

import static com.example.fwc.core.DeviceState.*;

import com.example.fwc.core.Model.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The state machine and scheduler. Every public method runs under the {@link EngineLock}, so only
 * one operation changes state at a time, even across controller instances; duplicate or concurrent
 * callbacks cannot race. No network I/O to devices happens here.
 *
 * <p>State lives in two places: the {@link CampaignStore} (durable, the source of truth) and the
 * {@link LiveState} (what the engine reads). Every change is written to the store first.
 */
public class CampaignEngine {
    private final CampaignStore store;
    private final LiveState state;
    private final EngineLock lock;
    private final Settings settings;
    private final Clock clock;

    /** Single instance: state in this JVM. */
    public CampaignEngine(CampaignStore store, Settings settings, Clock clock) {
        this(store, new InMemoryLiveState(), new LocalLock(), settings, clock);
    }

    /**
     * Shared state: with a shared {@code state} and {@code lock} (Redis), several instances can run
     * the same campaigns.
     */
    public CampaignEngine(CampaignStore store, LiveState state, EngineLock lock, Settings settings, Clock clock) {
        this.store = store;
        this.state = state;
        this.lock = lock;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * Starts a RUNNING campaign over {@code eligibleIds}. Devices that are still pending or in flight
     * in another unfinished campaign are left out, so no device runs two upgrades at once.
     *
     * @param eligibleIds devices matching the request's filter; duplicates are ignored
     * @throws IllegalArgumentException if no device is left
     */
    public CampaignView create(CampaignRequest request, List<String> eligibleIds) {
        return write(() -> {
            var busy = state.campaigns().stream()
                    .filter(c -> c.status() != CampaignStatus.COMPLETED)
                    .flatMap(c -> state.devices(c.id()).stream())
                    .filter(d -> !d.state().terminal())
                    .map(DeviceUpgrade::deviceId)
                    .collect(Collectors.toSet());
            long now = clock.millis();
            var targets = eligibleIds.stream().distinct().filter(id -> !busy.contains(id))
                    .map(id -> new DeviceUpgrade(id, PENDING, null, 0, now, 0, null, null))
                    .toList();
            if (targets.isEmpty()) throw new IllegalArgumentException("No eligible devices");

            var campaign = new Campaign(UUID.randomUUID().toString(), request, CampaignStatus.RUNNING, 0, 0, now);
            store.create(campaign, targets);
            state.create(campaign, targets);
            return viewOf(campaign.id());
        });
    }

    /** Applies timeouts, fills free slots, and returns the devices to nudge. */
    public List<String> tick() {
        return write(() -> {
            long now = clock.millis();
            var nudges = new ArrayList<String>();
            for (Campaign c : state.campaigns()) {
                // Completed campaigns only hold final, TIMED_OUT or UNREACHABLE devices: no timers left.
                if (c.status() == CampaignStatus.COMPLETED) continue;
                String id = c.id();
                var devices = state.devices(id);
                boolean expired = false;
                for (DeviceUpgrade d : devices) expired |= expire(id, d, now);
                evaluate(id);
                var campaign = state.campaign(id);
                if (campaign.status() != CampaignStatus.RUNNING) continue;

                var counts = state.counts(id);
                long free = campaign.request().maxConcurrent()
                        - Arrays.stream(DeviceState.values()).filter(DeviceState::inFlight)
                                .mapToLong(s -> counts.getOrDefault(s, 0L)).sum();
                if (free <= 0) continue;
                var ready = (expired ? state.devices(id) : devices).stream()
                        .filter(d -> d.state() == PENDING && d.notBefore() <= now)
                        // fresh devices before retries; device ID keeps the order stable
                        .sorted(Comparator.comparingInt(DeviceUpgrade::attempts).thenComparing(DeviceUpgrade::deviceId))
                        .limit(free)
                        .toList();
                for (DeviceUpgrade d : ready) {
                    move(id, d, NOTIFIED, null, d.commandKey(), d.attempts() + 1, 0);
                    nudges.add(d.deviceId());
                }
            }
            return nudges;
        });
    }

    /** Returns true if the device changed state. */
    private boolean expire(String campaignId, DeviceUpgrade d, long now) {
        long age = now - d.stateSince();
        switch (d.state()) {
            // Safe to retry: a nudge has no side effect on the device.
            case NOTIFIED -> {
                if (age < settings.nudgeTimeout().toMillis()) return false;
                if (d.attempts() >= settings.maxNudgeAttempts()) {
                    move(campaignId, d, UNREACHABLE, "NO_CONTACT");
                } else {
                    long notBefore = now + settings.retryBackoff().toMillis() * d.attempts();
                    move(campaignId, d, PENDING, null, d.commandKey(), d.attempts(), notBefore);
                }
                return true;
            }
            // Not safe to retry: the device may already be flashing, so never re-send Download.
            case DOWNLOAD_SENT -> {
                if (age < settings.ackTimeout().toMillis()) return false;
                move(campaignId, d, UPGRADING, "ACK_MISSING");
                return true;
            }
            case UPGRADING -> {
                if (age < settings.upgradeTimeout().toMillis()) return false;
                move(campaignId, d, TIMED_OUT, "UPGRADE_TIMEOUT");
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Handles an inform from a device. Uses it, in this order, as:
     * <ol>
     *   <li>a TransferComplete, matched to the campaign by command key (duplicates are ignored);</li>
     *   <li>evidence of the outcome: the target version means SUCCEEDED, even without
     *       TransferComplete; a {@code BOOT} on another version after a Download means FAILED;</li>
     *   <li>the answer to a nudge: a NOTIFIED device in a RUNNING campaign gets a Download.</li>
     * </ol>
     * Unknown devices get an empty command list.
     *
     * @return the commands for the device: at most one Download
     */
    public InformResponse inform(String deviceId, Inform in) {
        return write(() -> {
            var commands = new ArrayList<Command>();
            if (in.transferComplete() != null) transferComplete(deviceId, in.firmwareVersion(), in.transferComplete());

            for (String id : campaignIds()) {
                var d = state.device(id, deviceId);
                if (d == null || d.state().terminal() && d.state() != TIMED_OUT && d.state() != UNREACHABLE) continue;
                var campaign = state.campaign(id);
                var request = campaign.request();

                if (request.targetVersion().equals(in.firmwareVersion())) {
                    // The reported version is evidence even without TransferComplete.
                    move(id, d, SUCCEEDED, d.commandKey() == null ? "ALREADY_ON_TARGET" : "VERSION_CONFIRMED");
                } else if ("BOOT".equals(in.event()) && (d.state() == DOWNLOAD_SENT || d.state() == UPGRADING)) {
                    // Only BOOT counts: delayed duplicates of earlier informs still carry the old version.
                    move(id, d, FAILED, "BOOTED_OLD_VERSION");
                } else if (d.state() == NOTIFIED && campaign.status() == CampaignStatus.RUNNING) {
                    String key = UUID.randomUUID().toString();
                    move(id, d, DOWNLOAD_SENT, null, key, d.attempts(), 0);
                    commands.add(new Command("DOWNLOAD", key, request.imageUrl(), request.targetVersion()));
                }
                evaluate(id);
            }
            return new InformResponse(commands);
        });
    }

    private void transferComplete(String deviceId, String version, TransferComplete tc) {
        for (String id : campaignIds()) {
            var d = state.device(id, deviceId);
            if (d == null || d.commandKey() == null || !d.commandKey().equals(tc.commandKey())) continue;

            boolean ok = tc.faultCode() == 0 && state.campaign(id).request().targetVersion().equals(version);
            String reason = ok ? null : tc.faultCode() != 0 ? "FAULT_" + tc.faultCode() : "VERSION_MISMATCH";
            if (d.state().canMoveTo(ok ? SUCCEEDED : FAILED)) {
                move(id, withFault(d, tc.faultCode()), ok ? SUCCEEDED : FAILED, reason);
            } else if (d.state() == FAILED && d.faultCode() == null && tc.faultCode() != 0) {
                // Late report after BOOT already failed the device: keep the state, record the cause.
                put(id, new DeviceUpgrade(d.deviceId(), FAILED, d.commandKey(), d.attempts(),
                        d.stateSince(), 0, reason, tc.faultCode()));
            } // anything else is a duplicate
            evaluate(id);
        }
    }

    /**
     * Handles the device's answer to a Download. ACCEPTED moves it to UPGRADING; REJECTED fails it,
     * except {@code BUSY}, which is ignored and left to the ack timeout. Responses with an unknown or
     * old command key, and duplicates, change nothing.
     */
    public void commandResponse(String deviceId, CommandResponse response) {
        write(() -> {
            for (String id : campaignIds()) {
                var d = state.device(id, deviceId);
                if (d == null || d.commandKey() == null || !d.commandKey().equals(response.commandKey())) continue;
                if ("ACCEPTED".equals(response.status())) {
                    if (d.state() == DOWNLOAD_SENT) move(id, d, UPGRADING, null);
                } else if ("REJECTED".equals(response.status()) && !"BUSY".equals(response.reason())
                        && d.state().canMoveTo(FAILED)) {
                    move(id, d, FAILED, "REJECTED_" + response.reason());
                }
                evaluate(id);
            }
            return null;
        });
    }

    /**
     * Stops dispatching new devices. Nudged devices go back to PENDING; started upgrades finish.
     *
     * @throws NoSuchElementException if the campaign does not exist
     * @throws IllegalStateException if it is not RUNNING
     */
    public CampaignView pause(String id) {
        return write(() -> {
            require(id, CampaignStatus.RUNNING);
            stop(id, CampaignStatus.PAUSED);
            return viewOf(id);
        });
    }

    /**
     * Sets a PAUSED or HALTED campaign RUNNING again. After a halt the failure rate starts again
     * from the current outcomes, so the campaign is not halted again by the same failures.
     *
     * @throws NoSuchElementException if the campaign does not exist
     * @throws IllegalStateException if it is neither PAUSED nor HALTED
     */
    public CampaignView resume(String id) {
        return write(() -> {
            require(id, CampaignStatus.PAUSED, CampaignStatus.HALTED);
            var c = state.campaign(id);
            var counts = state.counts(id);
            var next = c.status() == CampaignStatus.HALTED
                    ? new Campaign(id, c.request(), CampaignStatus.RUNNING,
                            (int) count(counts, SUCCEEDED), (int) failures(counts), c.createdAt())
                    : c.withStatus(CampaignStatus.RUNNING);
            save(next);
            evaluate(id);
            return viewOf(id);
        });
    }

    /**
     * Current status, counts per state, failure rate and failure reasons.
     *
     * @throws NoSuchElementException if the campaign does not exist
     */
    public CampaignView view(String id) {
        return read(() -> viewOf(id));
    }

    /** Devices per state across all campaigns. */
    public Map<DeviceState, Long> totals() {
        return read(() -> {
            var out = new EnumMap<DeviceState, Long>(DeviceState.class);
            for (DeviceState s : DeviceState.values()) out.put(s, 0L);
            for (Campaign c : state.campaigns()) state.counts(c.id()).forEach((s, n) -> out.merge(s, n, Long::sum));
            return out;
        });
    }

    private CampaignView viewOf(String id) {
        var c = state.campaign(id);
        if (c == null) throw new NoSuchElementException("Unknown campaign " + id);
        var stored = state.counts(id);
        var counts = new EnumMap<DeviceState, Long>(DeviceState.class);
        for (DeviceState s : DeviceState.values()) counts.put(s, count(stored, s));
        var reasons = state.devices(id).stream()
                .filter(d -> d.state() == FAILED || d.state() == TIMED_OUT || d.state() == UNREACHABLE)
                .collect(Collectors.groupingBy(DeviceUpgrade::reason, TreeMap::new, Collectors.counting()));
        long done = count(stored, SUCCEEDED) + failures(stored);
        double rate = done == 0 ? 0 : 100.0 * failures(stored) / done;
        int total = (int) counts.values().stream().mapToLong(Long::longValue).sum();
        return new CampaignView(id, c.status(), total, counts, rate, reasons);
    }

    /** Halts on the failure threshold, completes when nothing is left to do. */
    private void evaluate(String id) {
        var c = state.campaign(id);
        if (c.status() == CampaignStatus.COMPLETED) return;
        var counts = state.counts(id);
        long failed = Math.max(0, failures(counts) - c.baseFailed());
        long sample = failed + Math.max(0, count(counts, SUCCEEDED) - c.baseSucceeded());
        long open = Arrays.stream(DeviceState.values()).filter(s -> !s.terminal()).mapToLong(s -> count(counts, s)).sum();
        if (c.status() == CampaignStatus.RUNNING && sample >= settings.minSampleSize()
                && 100.0 * failed / sample > c.request().failureThresholdPercent()) {
            stop(id, CampaignStatus.HALTED);
        } else if (open == 0) {
            save(c.withStatus(CampaignStatus.COMPLETED));
        }
    }

    /** Stops new work. Nudged devices go back to PENDING; started upgrades run to their outcome. */
    private void stop(String id, CampaignStatus status) {
        save(state.campaign(id).withStatus(status));
        for (DeviceUpgrade d : state.devices(id)) {
            if (d.state() == NOTIFIED) move(id, d, PENDING, null, d.commandKey(), d.attempts() - 1, 0);
        }
    }

    private List<String> campaignIds() {
        return state.campaigns().stream().map(Campaign::id).toList();
    }

    // UNREACHABLE is excluded: those devices never received the image, so it says nothing about it.
    private static long failures(Map<DeviceState, Long> counts) {
        return count(counts, FAILED) + count(counts, TIMED_OUT);
    }

    private static long count(Map<DeviceState, Long> counts, DeviceState s) {
        return counts.getOrDefault(s, 0L);
    }

    private void require(String id, CampaignStatus... allowed) {
        var c = state.campaign(id);
        if (c == null) throw new NoSuchElementException("Unknown campaign " + id);
        if (!List.of(allowed).contains(c.status())) {
            throw new IllegalStateException("Campaign is " + c.status());
        }
    }

    private static DeviceUpgrade withFault(DeviceUpgrade d, int faultCode) {
        return new DeviceUpgrade(d.deviceId(), d.state(), d.commandKey(), d.attempts(),
                d.stateSince(), d.notBefore(), d.reason(), faultCode);
    }

    private void move(String campaignId, DeviceUpgrade d, DeviceState to, String reason) {
        move(campaignId, d, to, reason, d.commandKey(), d.attempts(), 0);
    }

    private void move(String campaignId, DeviceUpgrade d, DeviceState to, String reason,
                      String commandKey, int attempts, long notBefore) {
        if (!d.state().canMoveTo(to)) throw new IllegalStateException(d.state() + " -> " + to);
        put(campaignId, new DeviceUpgrade(d.deviceId(), to, commandKey, attempts,
                clock.millis(), notBefore, reason, d.faultCode()));
    }

    // Store first, so the live state never runs ahead of the database.
    private void put(String campaignId, DeviceUpgrade d) {
        store.save(campaignId, d);
        state.put(campaignId, d);
    }

    private void save(Campaign c) {
        store.save(c);
        state.put(c);
    }

    /**
     * Runs a write under the lock. The live state is marked dirty for the duration: if this process
     * dies between a store write and the matching live-state write, the next operation sees the
     * mark and reloads the live state from the store.
     */
    private <T> T write(Supplier<T> operation) {
        return lock.run(() -> {
            ensureLoaded();
            state.markDirty();
            T result;
            try {
                result = operation.get();
            } catch (IllegalArgumentException | IllegalStateException | NoSuchElementException e) {
                // Rule violations are thrown before or between complete writes: both copies still agree.
                state.markClean();
                throw e;
            }
            state.markClean();
            return result;
        });
    }

    private <T> T read(Supplier<T> operation) {
        return lock.run(() -> {
            ensureLoaded();
            return operation.get();
        });
    }

    private void ensureLoaded() {
        if (!state.isClean()) state.reload(store.campaigns(), store.devices());
    }
}
