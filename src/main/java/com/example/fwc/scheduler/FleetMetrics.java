package com.example.fwc.scheduler;

import com.example.fwc.analytics.PinotClient;
import com.example.fwc.core.Model.CampaignStatus;
import com.example.fwc.persistence.FleetQueries;
import com.example.fwc.persistence.FleetQueries.CampaignSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.MultiGauge.Row;
import io.micrometer.core.instrument.Tags;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gauges read from the shared stores, so every scheduler instance reports the same values: take the
 * max in dashboards, not the sum. Only the newest campaigns get their own series.
 */
@Component
@ConditionalOnProperty("fwc.scheduler-enabled")
class FleetMetrics {
    private static final Logger log = LoggerFactory.getLogger(FleetMetrics.class);
    private static final int CAMPAIGNS = 20;

    private final FleetQueries queries;
    private final JdbcTemplate db;
    private final PinotClient pinot;
    private final MultiGauge devices;
    private final MultiGauge campaignDevices;
    private final MultiGauge campaignStatus;
    private final MultiGauge versions;
    private final MultiGauge pinotRows;
    private final AtomicLong outboxPending;
    private final AtomicLong outboxAgeMs;
    private final AtomicLong pinotUp;
    private Boolean pinotWasUp;

    FleetMetrics(FleetQueries queries, JdbcTemplate db, PinotClient pinot, MeterRegistry registry) {
        this.queries = queries;
        this.db = db;
        this.pinot = pinot;
        devices = MultiGauge.builder("fwc.devices").description("Devices per state, all campaigns").register(registry);
        campaignDevices = MultiGauge.builder("fwc.campaign.devices").description("Devices per state in a campaign").register(registry);
        campaignStatus = MultiGauge.builder("fwc.campaign.status").description("1 for the campaign's current status").register(registry);
        versions = MultiGauge.builder("fwc.device.versions").description("Devices per firmware version").register(registry);
        pinotRows = MultiGauge.builder("fwc.pinot.rows").description("Rows queryable in Pinot").register(registry);
        outboxPending = registry.gauge("fwc.outbox.pending", new AtomicLong());
        outboxAgeMs = registry.gauge("fwc.outbox.oldest.ms", new AtomicLong());
        pinotUp = registry.gauge("fwc.pinot.up", new AtomicLong());
    }

    @Scheduled(fixedDelayString = "${fwc.metrics-interval}")
    void refresh() {
        devices.register(queries.totals().entrySet().stream()
                .<Row<?>>map(e -> Row.of(Tags.of("state", e.getKey().name()), e.getValue())).toList(), true);
        versions.register(queries.versions().stream()
                .<Row<?>>map(v -> Row.of(Tags.of("version", v.version() == null ? "unknown" : v.version()), v.devices())).toList(), true);

        var deviceRows = new ArrayList<Row<?>>();
        var statusRows = new ArrayList<Row<?>>();
        for (CampaignSummary c : queries.campaigns(null, 0, CAMPAIGNS).items()) {
            var tags = Tags.of("campaign", c.id(), "target", c.targetVersion());
            c.counts().forEach((state, n) -> deviceRows.add(Row.of(tags.and("state", state.name()), n)));
            for (CampaignStatus s : CampaignStatus.values()) {
                statusRows.add(Row.of(tags.and("status", s.name()), s == c.status() ? 1 : 0));
            }
        }
        campaignDevices.register(deviceRows, true);
        campaignStatus.register(statusRows, true);

        db.query("SELECT COUNT(*), MIN(created_at) FROM outbox", rs -> {
            outboxPending.set(rs.getLong(1));
            outboxAgeMs.set(rs.getLong(1) == 0 ? 0 : Math.max(0, System.currentTimeMillis() - rs.getLong(2)));
        });
    }

    @Scheduled(fixedDelay = 15_000)
    void checkPinot() {
        boolean up;
        try {
            var rows = new ArrayList<Row<?>>();
            for (String table : List.of("campaign_events", "device_events", "device_versions")) {
                var result = pinot.query("SELECT COUNT(*) FROM " + table);
                rows.add(Row.of(Tags.of("table", table), result.get(0).get(0).asLong()));
            }
            pinotRows.register(rows, true);
            up = true;
        } catch (PinotClient.PinotException e) {
            up = false;
        }
        pinotUp.set(up ? 1 : 0);
        if (pinotWasUp == null || pinotWasUp != up) {
            if (up) log.info("Pinot is answering queries");
            else log.warn("Pinot is not answering queries; upgrades continue, analytics are unavailable");
        }
        pinotWasUp = up;
    }
}
