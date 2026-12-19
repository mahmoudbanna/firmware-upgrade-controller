package com.example.fwc.core;

import java.util.List;
import java.util.Map;

/** API payloads and persisted records. Times are epoch milliseconds unless stated otherwise. */
public final class Model {
    private Model() {}

    /**
     * Lifecycle of a campaign. {@code RUNNING} dispatches new devices; {@code PAUSED} (by an operator)
     * and {@code HALTED} (failure threshold exceeded) stop new dispatches but let started upgrades
     * finish; {@code COMPLETED} means no device is pending or in flight.
     */
    public enum CampaignStatus { RUNNING, PAUSED, HALTED, COMPLETED }

    /**
     * Body of {@code POST /campaigns}.
     *
     * @param targetVersion firmware version every device should end on
     * @param imageUrl where devices download the image from; sent in the Download command
     * @param deviceFilter which devices are eligible
     * @param maxConcurrent most devices in flight (NOTIFIED, DOWNLOAD_SENT, UPGRADING) at once
     * @param failureThresholdPercent halt when the failure rate goes above this, after the minimum sample
     */
    public record CampaignRequest(String targetVersion, String imageUrl, DeviceFilter deviceFilter,
                                  int maxConcurrent, double failureThresholdPercent) {}

    /** @param currentVersion only devices currently on this version are included */
    public record DeviceFilter(String currentVersion) {}

    /**
     * A campaign as stored.
     *
     * @param baseSucceeded SUCCEEDED count when the campaign was last resumed after a halt
     * @param baseFailed FAILED + TIMED_OUT count at that point; with {@code baseSucceeded} this makes
     *     the failure rate after a resume count only new outcomes, so it does not halt again at once
     */
    public record Campaign(String id, CampaignRequest request, CampaignStatus status,
                           int baseSucceeded, int baseFailed, long createdAt) {
        Campaign withStatus(CampaignStatus s) {
            return new Campaign(id, request, s, baseSucceeded, baseFailed, createdAt);
        }
    }

    /**
     * One device's progress in one campaign. Immutable: every change creates a new record.
     *
     * @param commandKey key of the Download sent to the device; null until DOWNLOAD_SENT. Responses
     *     and TransferCompletes are matched to the device by this key
     * @param attempts nudges sent so far
     * @param stateSince when the device entered {@code state}; timeouts are measured from here
     * @param notBefore earliest time a PENDING device may be nudged again (retry backoff); 0 = now
     * @param reason how the device reached its state, e.g. {@code VERSION_CONFIRMED},
     *     {@code FAULT_9010}, {@code UPGRADE_TIMEOUT} or {@code NO_CONTACT}; null while in progress
     * @param faultCode fault code from a TransferComplete, if one arrived
     */
    public record DeviceUpgrade(String deviceId, DeviceState state, String commandKey, int attempts,
                                long stateSince, long notBefore, String reason, Integer faultCode) {}

    /**
     * Body of {@code POST /devices/{id}/inform}, sent by a device.
     *
     * @param firmwareVersion version the device runs now; the main evidence of success or failure
     * @param event {@code PERIODIC}, {@code CONNECTION_REQUEST} (answer to a nudge), {@code BOOT}
     *     or {@code TRANSFER_COMPLETE}
     * @param transferComplete result of a Download, if the device reports one
     */
    public record Inform(String deviceId, String firmwareVersion, String event, TransferComplete transferComplete) {}

    /**
     * Result of a Download, carried in an inform.
     *
     * @param commandKey key of the Download it reports on
     * @param faultCode 0 for success, otherwise the device's fault code
     * @param startTime when the download started, epoch seconds
     * @param completeTime when the upgrade finished, epoch seconds
     */
    public record TransferComplete(String commandKey, int faultCode, double startTime, double completeTime) {}

    /**
     * Body of {@code POST /devices/{id}/command-response}: the device's answer to a Download.
     *
     * @param status {@code ACCEPTED} or {@code REJECTED}
     * @param reason rejection reason, e.g. {@code UNSUPPORTED_IMAGE}; {@code BUSY} is ignored
     */
    public record CommandResponse(String commandKey, String status, String reason) {}

    /** A command returned to a device in an inform response. Only {@code DOWNLOAD} exists. */
    public record Command(String type, String commandKey, String url, String targetVersion) {}

    /** Answer to an inform: the commands the device should run, usually none. */
    public record InformResponse(List<Command> commands) {}

    /**
     * What {@code GET /campaigns/{id}} returns.
     *
     * @param total devices in the campaign
     * @param counts devices per state; every state is present
     * @param failureRatePercent (FAILED + TIMED_OUT) / (SUCCEEDED + FAILED + TIMED_OUT); UNREACHABLE is excluded
     * @param failureReasons number of devices per reason, for FAILED, TIMED_OUT and UNREACHABLE
     */
    public record CampaignView(String id, CampaignStatus status, int total, Map<DeviceState, Long> counts,
                               double failureRatePercent, Map<String, Long> failureReasons) {}
}
