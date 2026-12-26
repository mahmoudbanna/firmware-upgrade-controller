package com.example.fwc.persistence;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.CampaignStatus;
import java.util.*;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Read-only queries behind the list endpoints and the metrics. They take no locks. */
@Component
public class FleetQueries {
    /** One page of results; {@code total} counts all matches. */
    public record Page<T>(long total, int page, int size, List<T> items) {}

    /** A campaign in {@code GET /campaigns}: its definition, status and progress. */
    public record CampaignSummary(String id, CampaignStatus status, String currentVersion, String targetVersion,
                                  String imageUrl, int maxConcurrent, double failureThresholdPercent, long createdAt,
                                  int total, Map<DeviceState, Long> counts, double failureRatePercent) {}

    /** @param activeCampaignId campaign the device is claimed by; null if it is free */
    public record DeviceSummary(String deviceId, String firmwareVersion, String previousVersion, Long versionChangedAt,
                                Long lastSeenAt, String activeCampaignId, DeviceState state) {}

    public record CampaignDevice(String deviceId, String firmwareVersion, DeviceState state, String reason,
                                 Integer faultCode, int attempts, long stateSince) {}

    public record DeviceCampaign(String campaignId, String targetVersion, DeviceState state, String reason,
                                 Integer faultCode, int attempts, long stateSince) {}

    public record VersionChange(String firmwareVersion, String previousVersion, String source, long changedAt) {}

    /** {@code GET /devices/{id}}: the device, every version it reported and every campaign it was in. */
    public record DeviceDetails(DeviceSummary device, List<VersionChange> versions, List<DeviceCampaign> campaigns) {}

    /** @param version null for devices that never reported one */
    public record VersionCount(String version, long devices) {}

    private static final String DEVICE = """
            SELECT d.*, u.state FROM devices d
            LEFT JOIN device_upgrades u ON u.campaign_id = d.active_campaign_id AND u.device_id = d.device_id
            """;

    private final NamedParameterJdbcTemplate db;

    public FleetQueries(NamedParameterJdbcTemplate db) {
        this.db = db;
    }

    /** Campaigns, newest first. */
    public Page<CampaignSummary> campaigns(CampaignStatus status, int page, int size) {
        String where = status == null ? "" : " WHERE status = :status";
        var params = page(page, size).addValue("status", status == null ? null : status.name());
        long total = count("SELECT COUNT(*) FROM campaigns" + where, params);
        var campaigns = db.query("SELECT * FROM campaigns" + where + " ORDER BY created_at DESC, id LIMIT :size OFFSET :offset",
                params, JdbcCampaignStore.CAMPAIGN);
        var counts = counts(campaigns.stream().map(Campaign::id).toList());
        return new Page<>(total, page, size, campaigns.stream().map(c -> summary(c, counts.get(c.id()))).toList());
    }

    private static CampaignSummary summary(Campaign c, Map<DeviceState, Long> stored) {
        var counts = new EnumMap<DeviceState, Long>(DeviceState.class);
        for (DeviceState s : DeviceState.values()) counts.put(s, stored == null ? 0 : stored.getOrDefault(s, 0L));
        var r = c.request();
        return new CampaignSummary(c.id(), c.status(), r.deviceFilter().currentVersion(), r.targetVersion(), r.imageUrl(),
                r.maxConcurrent(), r.failureThresholdPercent(), c.createdAt(),
                (int) counts.values().stream().mapToLong(Long::longValue).sum(), counts, CampaignEngine.failureRate(counts));
    }

    private Map<String, Map<DeviceState, Long>> counts(List<String> campaignIds) {
        var out = new HashMap<String, Map<DeviceState, Long>>();
        if (campaignIds.isEmpty()) return out;
        db.query("""
                SELECT campaign_id, state, COUNT(*) FROM device_upgrades WHERE campaign_id IN (:ids)
                GROUP BY campaign_id, state
                """, Map.of("ids", campaignIds), rs -> {
                    out.computeIfAbsent(rs.getString(1), k -> new EnumMap<>(DeviceState.class))
                            .put(DeviceState.valueOf(rs.getString(2)), rs.getLong(3));
                });
        return out;
    }

    /** @throws NoSuchElementException if the campaign does not exist */
    public CampaignSummary campaign(String id) {
        return db.query("SELECT * FROM campaigns WHERE id = :id", Map.of("id", id), JdbcCampaignStore.CAMPAIGN).stream()
                .findFirst().map(c -> summary(c, counts(List.of(id)).get(id)))
                .orElseThrow(() -> new NoSuchElementException("Unknown campaign " + id));
    }

    /** Devices of one campaign, most recently changed first. */
    public Page<CampaignDevice> campaignDevices(String campaignId, DeviceState state, String search, int page, int size) {
        String where = " WHERE u.campaign_id = :campaign" + (state == null ? "" : " AND u.state = :state")
                + (blank(search) ? "" : " AND u.device_id LIKE :search");
        var params = page(page, size).addValue("campaign", campaignId).addValue("search", like(search))
                .addValue("state", state == null ? null : state.name());
        long total = count("SELECT COUNT(*) FROM device_upgrades u" + where, params);
        return new Page<>(total, page, size, db.query("""
                SELECT u.*, d.firmware_version FROM device_upgrades u LEFT JOIN devices d ON d.device_id = u.device_id
                """ + where + " ORDER BY u.state_since DESC, u.device_id LIMIT :size OFFSET :offset", params,
                (rs, i) -> new CampaignDevice(rs.getString("device_id"), rs.getString("firmware_version"),
                        DeviceState.valueOf(rs.getString("state")), rs.getString("reason"),
                        rs.getObject("fault_code", Integer.class), rs.getInt("attempts"), rs.getLong("state_since"))));
    }

    /** All known devices, by ID. */
    public Page<DeviceSummary> devices(String version, String search, int page, int size) {
        String where = " WHERE 1 = 1" + (blank(version) ? "" : " AND d.firmware_version = :version")
                + (blank(search) ? "" : " AND d.device_id LIKE :search");
        var params = page(page, size).addValue("version", version).addValue("search", like(search));
        long total = count("SELECT COUNT(*) FROM devices d" + where, params);
        return new Page<>(total, page, size,
                db.query(DEVICE + where + " ORDER BY d.device_id LIMIT :size OFFSET :offset", params, FleetQueries::device));
    }

    /** @throws NoSuchElementException if the device was never seen */
    public DeviceDetails device(String deviceId) {
        var id = Map.of("id", deviceId);
        var device = db.query(DEVICE + " WHERE d.device_id = :id", id, FleetQueries::device).stream().findFirst()
                .orElseThrow(() -> new NoSuchElementException("Unknown device " + deviceId));
        var versions = db.query("SELECT * FROM device_version_history WHERE device_id = :id ORDER BY id DESC LIMIT 100", id,
                (rs, i) -> new VersionChange(rs.getString("firmware_version"), rs.getString("previous_version"),
                        rs.getString("source"), rs.getLong("changed_at")));
        var campaigns = db.query("""
                SELECT u.*, c.target_version FROM device_upgrades u JOIN campaigns c ON c.id = u.campaign_id
                WHERE u.device_id = :id ORDER BY c.created_at DESC LIMIT 100
                """, id, (rs, i) -> new DeviceCampaign(rs.getString("campaign_id"), rs.getString("target_version"),
                        DeviceState.valueOf(rs.getString("state")), rs.getString("reason"),
                        rs.getObject("fault_code", Integer.class), rs.getInt("attempts"), rs.getLong("state_since")));
        return new DeviceDetails(device, versions, campaigns);
    }

    /** Devices per firmware version, most common first. */
    public List<VersionCount> versions() {
        return db.query("SELECT firmware_version, COUNT(*) n FROM devices GROUP BY firmware_version ORDER BY n DESC, firmware_version",
                (rs, i) -> new VersionCount(rs.getString(1), rs.getLong(2)));
    }

    /** Devices per state over all campaigns. */
    public Map<DeviceState, Long> totals() {
        var out = new EnumMap<DeviceState, Long>(DeviceState.class);
        for (DeviceState s : DeviceState.values()) out.put(s, 0L);
        db.query("SELECT state, COUNT(*) FROM device_upgrades GROUP BY state", Map.of(),
                rs -> { out.put(DeviceState.valueOf(rs.getString(1)), rs.getLong(2)); });
        return out;
    }

    private static DeviceSummary device(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        String state = rs.getString("state");
        return new DeviceSummary(rs.getString("device_id"), rs.getString("firmware_version"), rs.getString("previous_version"),
                rs.getObject("version_changed_at", Long.class), rs.getObject("last_seen_at", Long.class),
                rs.getString("active_campaign_id"), state == null ? null : DeviceState.valueOf(state));
    }

    private long count(String sql, MapSqlParameterSource params) {
        Long n = db.queryForObject(sql, params, Long.class);
        return n == null ? 0 : n;
    }

    private static MapSqlParameterSource page(int page, int size) {
        if (page < 0 || size < 1 || size > 500) throw new IllegalArgumentException("page must be >= 0 and size 1-500");
        return new MapSqlParameterSource("size", size).addValue("offset", (long) page * size);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String like(String s) {
        return blank(s) ? null : "%" + s.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
