package com.example.fwc.web;

import com.example.fwc.core.Event;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * {@code GET /stream}: server-sent events with what is changing now. Each API instance reads every
 * event from Kafka in its own consumer group, so a browser sees all changes whichever instance it
 * is connected to. Events are sent in batches twice a second; a client that cannot keep up misses
 * batches, so clients must treat them as hints and read the state from the API.
 */
@ConditionalOnProperty("fwc.api-enabled")
@RestController
class LiveStream {
    private static final Logger log = LoggerFactory.getLogger(LiveStream.class);
    private static final int MAX_EVENTS = 50;

    record Change(String topic, JsonNode event) {}

    /** @param total events since the last batch; {@code events} holds only the newest of them */
    record Batch(int total, List<Change> events) {}

    private final ObjectMapper json;
    private final Map<SseEmitter, Boolean> clients = new ConcurrentHashMap<>(); // value: a send is running
    private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();
    private final Deque<Change> pending = new ArrayDeque<>();
    private int total;

    LiveStream(ObjectMapper json) {
        this.json = json;
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream() {
        var client = new SseEmitter(0L);
        client.onCompletion(() -> forget(client));
        client.onTimeout(() -> forget(client));
        client.onError(e -> forget(client));
        clients.put(client, false);
        log.info("Live client connected: clients={}", clients.size());
        send(client, SseEmitter.event().comment("connected"));
        return client;
    }

    @KafkaListener(topics = {Event.CAMPAIGNS_TOPIC, Event.DEVICE_EVENTS_TOPIC, Event.DEVICE_VERSIONS_TOPIC},
            groupId = "fwc-live-${random.uuid}", properties = "auto.offset.reset=latest")
    void onEvent(String message, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic) {
        if (clients.isEmpty()) return;
        try {
            var change = new Change(topic, json.readTree(message));
            synchronized (pending) {
                total++;
                pending.addLast(change);
                if (pending.size() > MAX_EVENTS) pending.removeFirst();
            }
        } catch (JsonProcessingException e) {
            log.error("Unreadable event skipped: topic={}", topic, e);
        }
    }

    @Scheduled(fixedDelay = 500)
    void flush() {
        Batch batch;
        synchronized (pending) {
            if (total == 0) return;
            batch = new Batch(total, List.copyOf(pending));
            pending.clear();
            total = 0;
        }
        clients.keySet().forEach(c -> send(c, SseEmitter.event().name("changes").data(batch, MediaType.APPLICATION_JSON)));
    }

    /** Keeps proxies from closing idle connections and finds clients that are gone. */
    @Scheduled(fixedDelay = 15_000)
    void heartbeat() {
        clients.keySet().forEach(c -> send(c, SseEmitter.event().comment("ping")));
    }

    /** A failed write to a closed connection, handed back by the container: nothing to answer. */
    @ExceptionHandler(IOException.class)
    void disconnected() {}

    private void forget(SseEmitter client) {
        if (clients.remove(client) != null) log.info("Live client disconnected: clients={}", clients.size());
    }

    private void send(SseEmitter client, SseEmitter.SseEventBuilder event) {
        if (!clients.replace(client, false, true)) return; // still busy with the last batch, or gone
        senders.execute(() -> {
            try {
                client.send(event);
            } catch (IOException | IllegalStateException e) {
                // The client is gone. The servlet container ends the request itself; completing it
                // from this thread too would race with that.
                forget(client);
            } finally {
                clients.replace(client, true, false);
            }
        });
    }
}
