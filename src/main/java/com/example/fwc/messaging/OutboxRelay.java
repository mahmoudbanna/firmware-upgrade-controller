package com.example.fwc.messaging;

import com.example.fwc.core.Event;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves events from the {@code outbox} table to Kafka. A row is deleted only after Kafka has
 * acknowledged it, so an event is never lost when Kafka or this process goes down, but can be sent
 * twice. One instance relays at a time (row lock in {@code job_locks}), which keeps the order of
 * events with the same key.
 */
@Component
@ConditionalOnProperty("fwc.scheduler-enabled")
class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 1000;

    private record Row(long id, String topic, String key, String payload) {}

    private final NamedParameterJdbcTemplate db;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final MeterRegistry metrics;
    private final Map<String, Long> published = new ConcurrentHashMap<>();
    private boolean failing;

    OutboxRelay(NamedParameterJdbcTemplate db, PlatformTransactionManager transactions,
                KafkaTemplate<String, String> kafka, MeterRegistry metrics) {
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.kafka = kafka;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${fwc.outbox-interval}")
    void relay() {
        try {
            Integer sent;
            do {
                sent = tx.execute(status -> relayBatch());
            } while (sent != null && sent == BATCH);
            if (failing) log.info("Outbox relay recovered");
            failing = false;
        } catch (Exception e) {
            metrics.counter("fwc.outbox.errors").increment();
            // Once per outage, not five times a second.
            if (!failing) log.error("Outbox relay failed; events stay in the outbox and are retried", e);
            failing = true;
        }
    }

    /** Device events come many times a second, so they are logged as a total. */
    @Scheduled(fixedDelay = 10_000)
    void logPublished() {
        var totals = new TreeMap<String, Long>();
        published.keySet().forEach(topic -> totals.put(topic, published.remove(topic)));
        if (!totals.isEmpty()) log.info("Events published to Kafka in the last 10 s: {}", totals);
    }

    private int relayBatch() {
        var lock = db.queryForList("SELECT name FROM job_locks WHERE name = 'outbox-relay' FOR UPDATE SKIP LOCKED",
                Map.of(), String.class);
        if (lock.isEmpty()) return 0; // another instance is relaying
        List<Row> rows = db.query("SELECT id, topic, msg_key, payload FROM outbox ORDER BY id LIMIT " + BATCH,
                (rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)));
        if (rows.isEmpty()) return 0;

        var acks = rows.stream().map(r -> kafka.send(r.topic(), r.key(), r.payload())).toList();
        try {
            for (var ack : acks) ack.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException("Kafka did not acknowledge", e);
        }
        db.update("DELETE FROM outbox WHERE id IN (:ids)", Map.of("ids", rows.stream().map(Row::id).toList()));

        var perTopic = rows.stream().collect(Collectors.groupingBy(Row::topic, Collectors.counting()));
        perTopic.forEach((topic, n) -> metrics.counter("fwc.outbox.published", "topic", topic).increment(n));
        rows.stream().filter(r -> r.topic().equals(Event.CAMPAIGNS_TOPIC))
                .forEach(r -> log.info("Campaign event published to Kafka: campaign={}", r.key()));
        perTopic.forEach((topic, n) -> published.merge(topic, n, Long::sum));
        return rows.size();
    }
}
