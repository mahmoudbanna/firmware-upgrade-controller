package com.example.fwc.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.fwc.core.Event.*;
import com.example.fwc.core.Model.*;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class CampaignEngineTest {
    private static class TestClock extends Clock {
        long now = 1_000_000;
        @Override public long millis() { return now; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    private final TestClock clock = new TestClock();
    private final InMemoryStore store = new InMemoryStore();
    private final Settings settings = new Settings(Duration.ofSeconds(30), Duration.ofSeconds(30),
            Duration.ofSeconds(600), Duration.ZERO, 2, 2);
    private final CampaignEngine engine = engine();

    private CampaignEngine engine() {
        return new CampaignEngine(store, settings, clock);
    }

    private String start(String... ids) {
        var request = new CampaignRequest("2.0.0", "http://img", new DeviceFilter("1.0.0"), 10, 20);
        return engine.create(request, List.of(ids)).id();
    }

    private static Inform inform(String version, String event, TransferComplete tc) {
        return new Inform("d", version, event, tc);
    }

    private String download(String device) {
        return engine.inform(device, inform("1.0.0", "CONNECTION_REQUEST", null)).commands().get(0).commandKey();
    }

    private long count(String id, DeviceState state) {
        return engine.view(id).counts().get(state);
    }

    @Test
    void duplicateTransferCompleteIsIdempotentAndStateSurvivesRestart() {
        var id = start("a");
        engine.tick();
        var key = download("a");
        engine.commandResponse("a", new CommandResponse(key, "ACCEPTED", null));
        var done = inform("2.0.0", "TRANSFER_COMPLETE", new TransferComplete(key, 0, 1, 2));
        engine.inform("a", done);
        engine.inform("a", done);
        assertEquals(1, count(id, DeviceState.SUCCEEDED));
        assertEquals(engine.view(id), engine().view(id));
    }

    @Test
    void onlyBootOnOldVersionFailsAnUpgradingDevice() {
        var id = start("a");
        engine.tick();
        var key = download("a");
        engine.commandResponse("a", new CommandResponse(key, "ACCEPTED", null));
        engine.inform("a", inform("1.0.0", "CONNECTION_REQUEST", null));
        assertEquals(1, count(id, DeviceState.UPGRADING));
        engine.inform("a", inform("1.0.0", "BOOT", null));
        assertEquals(1, count(id, DeviceState.FAILED));
    }

    @Test
    void silentDeviceIsRetriedThenUnreachable() {
        var id = start("a");
        for (int i = 0; i < 2; i++) {
            assertEquals(List.of("a"), engine.tick());
            clock.now += 31_000;
        }
        engine.tick();
        assertEquals(1, count(id, DeviceState.UNREACHABLE));
    }

    @Test
    void haltsAboveFailureThreshold() {
        var id = start("a", "b", "c");
        engine.tick();
        for (String device : List.of("a", "b")) {
            engine.commandResponse(device, new CommandResponse(download(device), "REJECTED", "UNSUPPORTED_IMAGE"));
        }
        assertEquals(Model.CampaignStatus.HALTED, engine.view(id).status());
        assertEquals(1, count(id, DeviceState.PENDING));
    }

    @Test
    void campaignsRunTogetherButNeverShareADevice() {
        var first = start("a", "b");
        var second = start("b", "c");
        assertEquals(2, engine.view(first).total());
        assertEquals(1, engine.view(second).total());
        assertEquals(List.of("a", "b", "c"), engine.tick());
        assertThrows(IllegalArgumentException.class, () -> start("a", "b", "c"));
    }

    @Test
    void finishedDeviceIsFreeForTheNextCampaign() {
        var first = start("a", "b");
        engine.tick();
        engine.inform("a", inform("2.0.0", "PERIODIC", null));
        var second = start("a", "b");
        assertEquals(1, engine.view(second).total());
        assertEquals(Model.CampaignStatus.RUNNING, engine.view(first).status());
    }

    @Test
    void neverExceedsMaxConcurrentAndRefillsFreedSlots() {
        var request = new CampaignRequest("2.0.0", "http://img", new DeviceFilter("1.0.0"), 2, 100);
        var id = engine.create(request, List.of("a", "b", "c", "d")).id();
        assertEquals(List.of("a", "b"), engine.tick());
        assertEquals(List.of(), engine.tick());
        engine.inform("a", inform("2.0.0", "BOOT", null));
        assertEquals(List.of("c"), engine.tick());
        assertEquals(2, count(id, DeviceState.NOTIFIED));
    }

    @Test
    void pauseReturnsNudgedDevicesAndResumeDispatchesThemAgain() {
        var id = start("a");
        engine.tick();
        assertEquals(1, engine.pause(id).counts().get(DeviceState.PENDING));
        assertEquals(List.of(), engine.tick());
        assertEquals(List.of(), engine.inform("a", inform("1.0.0", "PERIODIC", null)).commands());
        engine.resume(id);
        assertEquals(List.of("a"), engine.tick());
        assertThrows(IllegalStateException.class, () -> engine.resume(id));
    }

    @Test
    void completesOnTheTickAfterTheLastOutcome() {
        var id = start("a");
        engine.tick();
        engine.inform("a", inform("2.0.0", "BOOT", null));
        engine.tick();
        assertEquals(Model.CampaignStatus.COMPLETED, engine.view(id).status());
        assertEquals(List.of(), engine.unfinishedCampaigns());
    }

    @Test
    void tracksVersionsAndIgnoresDelayedDuplicates() {
        start("a");
        engine.tick();
        var before = inform("1.0.0", "CONNECTION_REQUEST", null);
        engine.inform("a", before);
        engine.inform("a", inform("2.0.0", "BOOT", null));
        engine.inform("a", before); // duplicate of the inform sent before the upgrade
        assertEquals("2.0.0", store.versions.get("a").version());
        engine.inform("a", inform("1.0.0", "BOOT", null)); // a real rollback
        assertEquals("1.0.0", store.versions.get("a").version());
        engine.inform("new", inform("9.9.9", "PERIODIC", null)); // not in any campaign
        assertEquals("9.9.9", store.versions.get("new").version());
    }

    @Test
    void publishesTheCampaignAndEveryStateChange() {
        var id = start("a");
        engine.tick();
        var key = download("a");
        engine.commandResponse("a", new CommandResponse(key, "ACCEPTED", null));
        engine.inform("a", inform("2.0.0", "TRANSFER_COMPLETE", new TransferComplete(key, 0, 1, 2)));
        engine.tick();
        assertEquals(List.of(DeviceState.NOTIFIED, DeviceState.DOWNLOAD_SENT, DeviceState.UPGRADING, DeviceState.SUCCEEDED),
                store.events.stream().filter(DeviceEvent.class::isInstance).map(e -> ((DeviceEvent) e).toState()).toList());
        assertEquals(List.of(Model.CampaignStatus.RUNNING, Model.CampaignStatus.COMPLETED),
                store.events.stream().filter(CampaignEvent.class::isInstance).map(e -> ((CampaignEvent) e).status()).toList());
        assertEquals(id, store.events.get(1).key());
    }
}
