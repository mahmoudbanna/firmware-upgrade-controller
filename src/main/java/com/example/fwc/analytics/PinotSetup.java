package com.example.fwc.analytics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Creates the Pinot schemas and tables from {@code resources/pinot} if they are missing. Retries
 * until it succeeds, so Pinot may start later than, or be down without affecting, the scheduler.
 */
@Component
@ConditionalOnProperty("fwc.scheduler-enabled")
class PinotSetup {
    private static final Logger log = LoggerFactory.getLogger(PinotSetup.class);
    private static final List<String> TABLES = List.of("campaign_events", "device_events", "device_versions");

    private final PinotClient pinot;
    private final String kafkaServers;
    private final String replicas;
    private boolean done;
    private boolean waiting;

    PinotSetup(PinotClient pinot, @Value("${fwc.pinot.kafka-servers}") String kafkaServers,
               @Value("${fwc.pinot.replication}") String replicas) {
        this.pinot = pinot;
        this.kafkaServers = kafkaServers;
        this.replicas = replicas;
    }

    @Scheduled(fixedDelay = 5_000)
    void create() {
        if (done) return;
        try {
            for (String table : TABLES) {
                if (pinot.tableExists(table)) continue;
                pinot.createSchema(resource(table + ".schema.json"));
                pinot.createTable(resource(table + ".table.json"));
                log.info("Pinot table created: {}", table);
            }
            done = true;
            log.info("Pinot tables ready");
        } catch (IOException e) {
            if (!waiting) log.info("Waiting for Pinot: {}", e.toString());
            waiting = true;
        }
    }

    private String resource(String name) throws IOException {
        return new ClassPathResource("pinot/" + name).getContentAsString(StandardCharsets.UTF_8)
                .replace("${KAFKA_SERVERS}", kafkaServers).replace("${REPLICATION}", replicas);
    }
}
