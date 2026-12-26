package com.example.fwc.scheduler;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.Event;
import com.example.fwc.core.Event.CampaignEvent;
import com.example.fwc.core.Model.CampaignStatus;
import com.example.fwc.simulator.SimulatorClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives the campaigns. A campaign event from Kafka starts a tick of that campaign at once; the
 * timer ticks every unfinished campaign, for timeouts and freed slots. Either way the tick reads
 * the campaign from the database, so a lost or repeated message does no harm.
 *
 * <p>Campaigns are ticked in parallel, so a large or slow one does not hold up the others. Nudges
 * are sent after the tick's transaction has committed.
 */
@Component
@ConditionalOnProperty("fwc.scheduler-enabled")
class CampaignScheduler {
    private static final Logger log = LoggerFactory.getLogger(CampaignScheduler.class);

    private final CampaignEngine engine;
    private final SimulatorClient simulator;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final ExecutorService workers;
    /** Campaigns queued or running here, so a slow one is not queued again on every timer run. */
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    CampaignScheduler(CampaignEngine engine, SimulatorClient simulator, ObjectMapper json, MeterRegistry metrics,
                      @Value("${fwc.scheduler-threads}") int threads) {
        this.engine = engine;
        this.simulator = simulator;
        this.json = json;
        this.metrics = metrics;
        this.workers = Executors.newFixedThreadPool(threads, Thread.ofPlatform().name("campaign-", 1).factory());
    }

    @KafkaListener(topics = Event.CAMPAIGNS_TOPIC, groupId = "fwc-scheduler")
    void onCampaign(String message) {
        CampaignEvent event;
        try {
            event = json.readValue(message, CampaignEvent.class);
        } catch (JsonProcessingException e) {
            log.error("Unreadable campaign event skipped: {}", message, e);
            return;
        }
        log.info("Campaign event received: campaign={} type={} status={}", event.campaignId(), event.type(), event.status());
        if (event.status() == CampaignStatus.RUNNING) submit(event.campaignId());
    }

    @Scheduled(fixedDelayString = "${fwc.tick-interval}")
    void tick() {
        engine.unfinishedCampaigns().forEach(this::submit);
    }

    private void submit(String campaignId) {
        if (!active.add(campaignId)) return;
        workers.execute(() -> {
            try {
                var nudges = metrics.timer("fwc.tick").record(() -> engine.tick(campaignId));
                nudges.forEach(simulator::nudge);
            } catch (RuntimeException e) {
                metrics.counter("fwc.tick.errors").increment();
                log.error("Tick failed, retried on the next one: campaign={}", campaignId, e);
            } finally {
                active.remove(campaignId);
            }
        });
    }

    @PreDestroy
    void stop() {
        workers.shutdown();
    }
}
