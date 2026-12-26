package com.example.fwc.persistence;

import static org.junit.jupiter.api.Assertions.*;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Model.*;
import com.example.fwc.core.Settings;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.jdbc.JdbcTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The engine on the real SQL and the real Flyway migrations, against H2 in MySQL mode. There is no
 * test transaction, so everything commits as in production.
 */
@JdbcTest(properties = "spring.datasource.url=jdbc:h2:mem:fwc;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JdbcCampaignStore.class, FleetQueries.class, JdbcCampaignStoreTest.Json.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcCampaignStoreTest {
    @TestConfiguration
    static class Json {
        @Bean ObjectMapper json() { return new ObjectMapper(); }
    }

    @Autowired JdbcCampaignStore store;
    @Autowired FleetQueries queries;
    @Autowired JdbcTemplate db;

    private final Settings settings = new Settings(Duration.ofSeconds(30), Duration.ofSeconds(30),
            Duration.ofMinutes(10), Duration.ofSeconds(30), 3, 100);
    private CampaignEngine engine;

    @BeforeEach
    void setUp() {
        JdbcTestUtils.deleteFromTables(db, "campaigns", "device_upgrades", "devices", "device_version_history", "outbox");
        engine = new CampaignEngine(store, settings, Clock.systemUTC());
    }

    private static CampaignRequest request(String target, int maxConcurrent) {
        return new CampaignRequest(target, "http://img", new DeviceFilter("1.0.0"), maxConcurrent, 20);
    }

    private static Inform inform(String device, String version, String event, TransferComplete tc) {
        return new Inform(device, version, event, tc);
    }

    private long events(String topic) {
        return JdbcTestUtils.countRowsInTableWhere(db, "outbox", "topic = '" + topic + "'");
    }

    @Test
    void upgradeIsStoredWithItsVersionAndEvents() {
        var id = engine.create(request("2.0.0", 10), List.of("x", "y")).id();
        assertEquals(List.of("x", "y"), engine.tick());
        var key = engine.inform("x", inform("x", "1.0.0", "CONNECTION_REQUEST", null)).commands().get(0).commandKey();
        engine.commandResponse("x", new CommandResponse(key, "ACCEPTED", null));
        engine.inform("x", inform("x", "2.0.0", "TRANSFER_COMPLETE", new TransferComplete(key, 0, 1, 2)));

        var restarted = new CampaignEngine(store, settings, Clock.systemUTC());
        assertEquals(1, restarted.view(id).counts().get(DeviceState.SUCCEEDED));
        assertEquals(1, restarted.view(id).counts().get(DeviceState.NOTIFIED));
        assertEquals(1, events("fwc.campaigns"));
        assertEquals(5, events("fwc.device-events")); // x: 4 changes, y: 1
        assertEquals(3, events("fwc.device-versions")); // both registered, x upgraded

        var x = queries.device("x");
        assertEquals("2.0.0", x.device().firmwareVersion());
        assertNull(x.device().activeCampaignId());
        assertEquals(List.of("2.0.0", "1.0.0"), x.versions().stream().map(FleetQueries.VersionChange::firmwareVersion).toList());
        assertEquals(id, queries.device("y").device().activeCampaignId());
        assertEquals(DeviceState.NOTIFIED, queries.device("y").device().state());
    }

    @Test
    void listsFilterAndPage() {
        var first = engine.create(request("2.0.0", 1), List.of("a1", "a2", "b_1")).id();
        engine.create(request("3.0.0", 1), List.of("c"));
        assertEquals(2, queries.campaigns(null, 0, 1).total());
        assertEquals(1, queries.campaigns(null, 0, 1).items().size());
        assertEquals(0, queries.campaigns(CampaignStatus.HALTED, 0, 10).total());
        assertEquals(3, queries.campaign(first).total());
        assertEquals(2, queries.devices("1.0.0", "a", 0, 10).total());
        assertEquals(1, queries.devices(null, "_", 0, 10).total());
        assertEquals(1, queries.campaignDevices(first, DeviceState.PENDING, "a2", 0, 10).total());
        assertEquals(List.of(new FleetQueries.VersionCount("1.0.0", 4)), queries.versions());
        assertThrows(NoSuchElementException.class, () -> queries.device("nope"));
    }

    @Test
    void concurrentCampaignsNeverClaimTheSameDevice() throws Exception {
        var ids = IntStream.range(0, 200).mapToObj(i -> "d" + i).toList();
        var results = inParallel(IntStream.range(0, 4).<Callable<Integer>>mapToObj(i -> () -> {
            try {
                return engine.create(request("2.0." + i, 10), ids).total();
            } catch (IllegalArgumentException e) {
                return 0; // every device was already taken
            }
        }).toList());
        assertEquals(200, results.stream().mapToInt(Integer::intValue).sum());
        assertEquals(200, JdbcTestUtils.countRowsInTable(db, "device_upgrades"));
    }

    @Test
    void parallelDuplicateInformsGetOneDownload() throws Exception {
        engine.create(request("2.0.0", 10), List.of("x"));
        engine.tick();
        var body = inform("x", "1.0.0", "CONNECTION_REQUEST", null);
        var results = inParallel(Collections.nCopies(8, (Callable<Integer>) () -> engine.inform("x", body).commands().size()));
        assertEquals(1, results.stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void parallelTicksKeepMaxConcurrent() throws Exception {
        var ids = IntStream.range(0, 100).mapToObj(i -> "d" + i).toList();
        var id = engine.create(request("2.0.0", 30), ids).id();
        var nudges = inParallel(Collections.nCopies(8, (Callable<Integer>) () -> engine.tick(id).size()));
        assertEquals(30, nudges.stream().mapToInt(Integer::intValue).sum());
        assertEquals(30, engine.view(id).counts().get(DeviceState.NOTIFIED));
    }

    private static <T> List<T> inParallel(List<Callable<T>> tasks) throws Exception {
        try (var pool = Executors.newFixedThreadPool(tasks.size())) {
            var out = new ArrayList<T>();
            for (var f : pool.invokeAll(tasks)) out.add(f.get());
            return out;
        }
    }
}
