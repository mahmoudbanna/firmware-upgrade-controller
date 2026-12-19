package com.example.fwc.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Model.*;
import com.example.fwc.core.Settings;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs against real Hibernate and an in-memory H2 (@DataJpaTest replaces the file database). There is
 * no test transaction, so every save commits as in production; {@link #cleanUp()} deletes the rows.
 */
@DataJpaTest
@Import(JpaCampaignStore.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JpaCampaignStoreTest {
    @Autowired JpaCampaignStore store;
    @Autowired CampaignRepository campaignRepository;
    @Autowired DeviceUpgradeRepository deviceRepository;

    private final Settings settings = new Settings(Duration.ofSeconds(30), Duration.ofSeconds(30),
            Duration.ofMinutes(10), Duration.ofSeconds(30), 3, 100);

    @AfterEach
    void cleanUp() {
        deviceRepository.deleteAllInBatch();
        campaignRepository.deleteAllInBatch();
    }

    @Test
    void roundTripsCampaignsAndDevices() {
        var request = new CampaignRequest("2.0.0", "http://img", new DeviceFilter("1.0.0"), 5, 20.5);
        var campaign = new Campaign("c1", request, CampaignStatus.RUNNING, 0, 0, 42);
        var a = new DeviceUpgrade("a", DeviceState.PENDING, null, 0, 42, 0, null, null);
        var b = new DeviceUpgrade("b", DeviceState.PENDING, null, 0, 42, 0, null, null);
        store.create(campaign, List.of(a, b));

        var failed = new DeviceUpgrade("b", DeviceState.FAILED, "k", 1, 50, 0, "FAULT_9010", 9010);
        var halted = new Campaign("c1", request, CampaignStatus.HALTED, 3, 4, 42);
        store.save("c1", failed);
        store.save(halted);

        assertEquals(List.of(halted), store.campaigns());
        assertEquals(List.of(new StoredDevice("c1", a), new StoredDevice("c1", failed)),
                store.devices().stream().sorted(Comparator.comparing(d -> d.device().deviceId())).toList());
    }

    @Test
    void engineStateSurvivesRestart() {
        var engine = new CampaignEngine(store, settings, Clock.systemUTC());
        var request = new CampaignRequest("2.0.0", "http://img", new DeviceFilter("1.0.0"), 10, 20);
        var id = engine.create(request, List.of("x", "y")).id();
        engine.tick();
        var key = engine.inform("x", new Inform("x", "1.0.0", "CONNECTION_REQUEST", null)).commands().get(0).commandKey();
        engine.commandResponse("x", new CommandResponse(key, "ACCEPTED", null));
        engine.inform("x", new Inform("x", "2.0.0", "TRANSFER_COMPLETE", new TransferComplete(key, 0, 1, 2)));

        var restarted = new CampaignEngine(store, settings, Clock.systemUTC());
        assertEquals(engine.view(id), restarted.view(id));
        assertEquals(1, restarted.view(id).counts().get(DeviceState.SUCCEEDED));
        assertEquals(1, campaignRepository.count());
        assertEquals(2, deviceRepository.count());
    }
}
