package com.example.fwc.analytics;

import com.example.fwc.core.DeviceState;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;

/** Time series and durations over the event history, computed by Pinot. */
@Component
public class Analytics {
    /** Events in the bucket starting at {@code ts}, per series; series without events are missing. */
    public record Bucket(long ts, Map<String, Long> counts) {}

    /** How long devices stayed in {@code state} before leaving it. */
    public record Stage(DeviceState state, long devices, double averageMs, double p50Ms, double p95Ms) {}

    /** @param timeline devices entering each state per bucket; empty buckets are left out */
    public record CampaignAnalytics(long bucketMs, List<Bucket> timeline, List<Stage> stages) {}

    /**
     * @param states devices entering each state per bucket, all campaigns
     * @param versions version changes per bucket, by new version
     */
    public record Overview(long from, long to, long bucketMs, List<Bucket> states, List<Bucket> versions) {}

    private static final long[] BUCKETS_MS = {5_000, 10_000, 30_000, 60_000, 300_000, 900_000, 3_600_000, 21_600_000, 86_400_000};
    private static final int TARGET_BUCKETS = 90;

    private final PinotClient pinot;

    Analytics(PinotClient pinot) {
        this.pinot = pinot;
    }

    /** @throws IllegalArgumentException if {@code campaignId} is not a UUID */
    public CampaignAnalytics campaign(String campaignId) {
        // Normalised through UUID, so nothing but a UUID reaches the SQL.
        String where = " WHERE campaignId = '" + UUID.fromString(campaignId) + "'";
        var range = pinot.query("SELECT MIN(ts), MAX(ts), COUNT(*) FROM device_events" + where).path(0);
        if (range.path(2).asLong() == 0) return new CampaignAnalytics(BUCKETS_MS[0], List.of(), List.of());
        long bucket = bucketFor(range.path(1).asLong() - range.path(0).asLong());

        var stages = new ArrayList<Stage>();
        for (JsonNode r : pinot.query("SELECT fromState, COUNT(*), AVG(durationMs), PERCENTILETDIGEST(durationMs, 50), "
                + "PERCENTILETDIGEST(durationMs, 95) FROM device_events" + where + " GROUP BY fromState LIMIT 100")) {
            stages.add(new Stage(DeviceState.valueOf(r.get(0).asText()), r.get(1).asLong(), r.get(2).asDouble(),
                    r.get(3).asDouble(), r.get(4).asDouble()));
        }
        stages.sort(Comparator.comparing(Stage::state));
        return new CampaignAnalytics(bucket, buckets("device_events", "toState", where, "", bucket), stages);
    }

    /** The last {@code minutes} minutes over all campaigns. */
    public Overview overview(int minutes) {
        if (minutes < 1 || minutes > 43_200) throw new IllegalArgumentException("minutes must be 1-43200");
        long to = System.currentTimeMillis();
        long from = to - minutes * 60_000L;
        long bucket = bucketFor(to - from);
        String where = " WHERE ts >= " + from;
        return new Overview(from, to, bucket, buckets("device_events", "toState", where, "", bucket),
                // The table keeps the newest row per device; skipUpsert reads every change.
                buckets("device_versions", "firmwareVersion", where + " AND previousVersion <> 'null'",
                        " OPTION(skipUpsert=true)", bucket));
    }

    private List<Bucket> buckets(String table, String series, String where, String options, long bucketMs) {
        var out = new TreeMap<Long, Map<String, Long>>();
        String bucket = "FLOOR(ts / " + bucketMs + ")";
        for (JsonNode r : pinot.query("SELECT " + bucket + ", " + series + ", COUNT(*) FROM " + table + where
                + " GROUP BY " + bucket + ", " + series + " LIMIT 10000" + options)) {
            out.computeIfAbsent(r.get(0).asLong() * bucketMs, k -> new TreeMap<>()).put(r.get(1).asText(), r.get(2).asLong());
        }
        return out.entrySet().stream().map(e -> new Bucket(e.getKey(), e.getValue())).toList();
    }

    private static long bucketFor(long rangeMs) {
        for (long b : BUCKETS_MS) if (rangeMs / b <= TARGET_BUCKETS) return b;
        return BUCKETS_MS[BUCKETS_MS.length - 1];
    }
}
