# Firmware upgrade campaign controller

Spring Boot 3, Java 21, Maven, Spring Data JPA (Hibernate) on MySQL, Redis. Runs as several
instances behind nginx.

## Run

    docker compose up --build          # API :8080 (nginx -> 2 controllers), simulator :9000, 1000 devices
    CONTROLLER_PORT=8081 docker compose up --build   # if host port 8080 is taken
    CONTROLLER_REPLICAS=3 docker compose up --build  # more controller instances

The stack also runs MySQL (:3306), Redis (:6379), Prometheus (:9090) and Grafana (:80, set `GRAFANA_PORT` to change it).
`MYSQL_PORT` / `REDIS_PORT` change the first two host ports.

Without Docker (Java 21+, Maven, and `pip install fastapi uvicorn httpx` for the simulator), using
MySQL and Redis from compose, in two terminals:

    docker compose up -d --wait mysql redis
    mvn package && java -jar target/app.jar
    cd simulator && CONTROLLER_URL=http://localhost:8080 uvicorn fw_simulator:app --port 9000

Create and follow a campaign:

    curl -XPOST localhost:8080/campaigns -H 'Content-Type: application/json' -d '{"targetVersion":"2.0.0",
      "imageUrl":"http://img/2.0.0.bin","deviceFilter":{"currentVersion":"1.0.0"},
      "maxConcurrent":150,"failureThresholdPercent":20}'
    curl localhost:8080/campaigns/{id}
    curl -XPOST localhost:8080/campaigns/{id}/pause      # or /resume

Tuning parameters are in `src/main/resources/application.yml`.

## Watch a campaign on the dashboard

`docker compose up` also starts Prometheus and Grafana, with a dashboard that is loaded automatically.

**1. Start the stack.** `--wait` returns once every service is ready. Add `-v` to `down` first
if you want to start from an empty database (otherwise earlier campaigns are counted too).

```bash
docker compose down -v                    # optional: clean start
docker compose up -d --build --wait       # controller, simulator, Prometheus, Grafana
```

**2. Start a campaign** so there is something to watch (1000 devices, about 10 minutes).

```bash
curl -sS -XPOST localhost:8080/campaigns -H 'Content-Type: application/json' -d '{"targetVersion":"2.0.0","imageUrl":"http://img/2.0.0.bin","deviceFilter":{"currentVersion":"1.0.0"},"maxConcurrent":150,"failureThresholdPercent":20}' | jq '{id,status,total}'
```

**3. Open the dashboard:** http://localhost (on macOS: `open http://localhost`). It opens
on *Firmware campaign controller* and refreshes every 5 seconds. No login is needed to view it; log
in as `admin` / `admin` to edit.

**4. What to look at**

| Panel | What it shows |
|---|---|
| Top tiles | Devices tracked, in flight (≤ `maxConcurrent`), succeeded, failed or timed out, unreachable, failure rate |
| Devices by state | Stacked over time: `PENDING` drains into `SUCCEEDED` / `FAILED` |
| Devices by state now | Current count per state |
| Request tiles | Requests sent and received since the controller started, errors, error % over 5 minutes |
| Inbound requests by endpoint / status code | Requests per second from devices and API clients |
| Outbound requests by endpoint and status | Nudges (`connection-request`) and device-list calls per second |
| Errors by endpoint and status | Failed requests per second, `in` (received) and `out` (sent); empty means no errors |
| Counter tables | The exact totals behind the charts |

**5. Try it (optional)**

```bash
ID=<id from step 2>
curl -sS -XPOST localhost:8080/campaigns/$ID/pause | jq .status    # in flight drops, PENDING stops draining
curl -sS -XPOST localhost:8080/campaigns/$ID/resume | jq .status
curl -sS localhost:8080/campaigns/does-not-exist                     # shows up as an inbound 404 error
```

**6. Stop**

```bash
docker compose down        # keeps the campaign database
docker compose down -v     # also deletes it
```

Other URLs: Prometheus at http://localhost:9090 (scrapes the controller every 5s, see
`monitoring/prometheus.yml`), raw metrics at http://localhost:8080/actuator/prometheus
(through nginx, so each request shows one replica's counters). If port
8080 is taken, start with `CONTROLLER_PORT=8081` and use 8081 in the commands above; Grafana and
Prometheus ports do not change.

## Manual test: full cycle

The normal simulator drives every device by itself. `docker-compose.manual.yml` replaces it with
3 devices that never call the controller, so you play the devices with curl. It also raises the
nudge timeout to 10 minutes. The `-p fwc-manual` project has its own database volume. Device IDs
are fixed by the simulator seed. Run all steps in one shell, since they share variables (needs `jq`).
If a command prints nothing or `curl: (3)`, the variables are not set in this shell: run step 0 again.
`curl: (7) Failed to connect` means the stack is not running.

**0. Start and set variables**

```bash
export CONTROLLER_PORT=8080   # or 8081 if 8080 is taken
docker compose -p fwc-manual -f docker-compose.yml -f docker-compose.manual.yml up -d --build --wait
B=localhost:$CONTROLLER_PORT; H='Content-Type: application/json'
A=GW-BDD640FB0667; D=GW-1A3D1FA7BC89; C=GW-972A84691641
```

**1. List devices** (all on 1.0.0)

```bash
curl -sS localhost:9000/devices | jq
```

**2. Create a campaign.** The full response is printed, and the ID is saved in `ID`. The `sleep`
gives the controller's 1-second tick time to notify the devices.

```bash
R=$(curl -sS -XPOST $B/campaigns -H "$H" -d '{"targetVersion":"2.0.0","imageUrl":"http://img/2.0.0.bin","deviceFilter":{"currentVersion":"1.0.0"},"maxConcurrent":3,"failureThresholdPercent":50}'); echo "$R" | jq; ID=$(echo "$R" | jq -r .id); sleep 2
```

If there is no `id`, the response says why:

- `502 Simulator unavailable`: the simulator is not up yet. Step 0's `--wait` prevents this.
- `400 No eligible devices`: an unfinished campaign from an earlier run still holds the 3 devices,
  because data is kept between runs. Run step 11 (`down -v`), then start again from step 0.

**3. Check status.** All 3 devices are `NOTIFIED`.

```bash
curl -sS $B/campaigns/$ID | jq '{status,counts}'
```

**4. Pause and resume.** Pause puts the devices back in `PENDING`; resume notifies them again on the
next tick.

```bash
curl -sS -XPOST $B/campaigns/$ID/pause | jq '{status,counts}'
curl -sS -XPOST $B/campaigns/$ID/resume | jq '{status}'; sleep 2
```

In steps 5, 8 and 9 the inform response is printed and its `commandKey` is saved. If `commands` is
empty, the device is not `NOTIFIED` yet: wait a second and run the step again.

**5. Device A informs and receives a DOWNLOAD command.** Its `commandKey` is saved in `KA`.

```bash
R=$(curl -sS -XPOST $B/devices/$A/inform -H "$H" -d "{\"deviceId\":\"$A\",\"firmwareVersion\":\"1.0.0\",\"event\":\"CONNECTION_REQUEST\"}"); echo "$R" | jq; KA=$(echo "$R" | jq -r '.commands[0].commandKey')
```

**6. A accepts.** Prints `HTTP 200`; A is now `UPGRADING`.

```bash
curl -sS -w 'HTTP %{http_code}\n' -XPOST $B/devices/$A/command-response -H "$H" -d "{\"commandKey\":\"$KA\",\"status\":\"ACCEPTED\"}"
curl -sS $B/campaigns/$ID | jq .counts
```

**7. A reports the finished upgrade on 2.0.0.** Prints `{"commands":[]}`; A is now `SUCCEEDED`.

```bash
curl -sS -XPOST $B/devices/$A/inform -H "$H" -d "{\"deviceId\":\"$A\",\"firmwareVersion\":\"2.0.0\",\"event\":\"TRANSFER_COMPLETE\",\"transferComplete\":{\"commandKey\":\"$KA\",\"faultCode\":0,\"startTime\":1797465600,\"completeTime\":1797465780}}"; echo
```

**8. Device D rejects the image.** D is now `FAILED` with reason `REJECTED_UNSUPPORTED_IMAGE`.

```bash
R=$(curl -sS -XPOST $B/devices/$D/inform -H "$H" -d "{\"deviceId\":\"$D\",\"firmwareVersion\":\"1.0.0\",\"event\":\"CONNECTION_REQUEST\"}"); echo "$R" | jq; KD=$(echo "$R" | jq -r '.commands[0].commandKey')
curl -sS -w 'HTTP %{http_code}\n' -XPOST $B/devices/$D/command-response -H "$H" -d "{\"commandKey\":\"$KD\",\"status\":\"REJECTED\",\"reason\":\"UNSUPPORTED_IMAGE\"}"
```

**9. Device C accepts, then reports fault 9010.** C is now `FAILED` with reason `FAULT_9010`.

```bash
R=$(curl -sS -XPOST $B/devices/$C/inform -H "$H" -d "{\"deviceId\":\"$C\",\"firmwareVersion\":\"1.0.0\",\"event\":\"CONNECTION_REQUEST\"}"); echo "$R" | jq; KC=$(echo "$R" | jq -r '.commands[0].commandKey')
curl -sS -w 'HTTP %{http_code}\n' -XPOST $B/devices/$C/command-response -H "$H" -d "{\"commandKey\":\"$KC\",\"status\":\"ACCEPTED\"}"
curl -sS -XPOST $B/devices/$C/inform -H "$H" -d "{\"deviceId\":\"$C\",\"firmwareVersion\":\"1.0.0\",\"event\":\"TRANSFER_COMPLETE\",\"transferComplete\":{\"commandKey\":\"$KC\",\"faultCode\":9010,\"startTime\":1797465600,\"completeTime\":1797465780}}"; echo
```

**10. Final status:** `COMPLETED`, 1 succeeded, 2 failed, failure rate 66.7%.

```bash
curl -sS $B/campaigns/$ID | jq
```

**11. Tear down.** `-v` also deletes this test database.

```bash
docker compose -p fwc-manual -f docker-compose.yml -f docker-compose.manual.yml down -v
```

Variations:

- **Duplicate:** repeat step 7. Nothing changes, because finished devices ignore repeats.
- **Reboot on old firmware:** in step 9, send `"event":"BOOT"` with `"firmwareVersion":"1.0.0"` and no
  `transferComplete`. The device becomes `FAILED` with reason `BOOTED_OLD_VERSION`.
- **Success without a report:** in step 7, send `"event":"PERIODIC"` with `"firmwareVersion":"2.0.0"`.
  The device still becomes `SUCCEEDED`, because the version alone proves the upgrade.

The failure threshold only applies after `min-sample-size` (100) outcomes, so this 3-device
campaign never halts. Use the normal stack to test halting.

## Architecture

![System architecture: nginx, controller replicas, MySQL, Redis, simulator, monitoring](docs/arch-images/system-architecture.png)

Every engine operation, on any replica, runs the same way:

![One engine operation: lock, reload check, MySQL then Redis writes, release](docs/arch-images/engine-operation.png)

The diagrams are in `docs/arch-images/`: PNG and SVG, plus the Mermaid source (`.mmd`) to edit
them. After editing a source, export the PNG and SVG again with any Mermaid renderer.

Code layout: `web` (REST controllers, scheduler, simulator client), `core` (engine, rules,
interfaces; no Spring), `persistence` (JPA store for MySQL), `redis` (live state and lock).

`core` has no Spring dependency. It defines three interfaces, each with an in-memory version used
by the unit tests:

- **`CampaignStore`: MySQL, the source of truth.** `persistence` implements it with Hibernate
  entities (`campaigns`, `device_upgrades` tables, one column per field) in the `mysql-data` volume.
  Tables are created by `ddl-auto: update`; a production setup would use Flyway or Liquibase. To
  start clean, run `docker compose down -v`.
- **`LiveState`: Redis, what the engine reads.** Shared by all replicas: a hash per campaign's
  devices, plus a count per state, so status checks and metrics never load every device.
- **`EngineLock`: a Redis lock** (`SET NX` with a 30s lease, released only by its holder). Every
  engine operation runs under it, so only one operation changes state at a time across all
  replicas. That is what keeps duplicate callbacks on different replicas from racing and keeps
  `maxConcurrent` exact while every replica runs the scheduler.

Each change is written to MySQL first, then Redis, and no device network call runs under the lock.
A `fwc:dirty` marker is set while an operation writes; if a replica dies between the two writes, or
Redis loses its data (it has no volume), the next operation finds the marker or the missing
`fwc:loaded` key and rebuilds Redis from MySQL.

## State machine

![Device state machine](docs/arch-images/device-state-machine.png)

| State | Waiting for | Timeout | On timeout |
|---|---|---|---|
| PENDING | a free slot (`maxConcurrent`) and the retry backoff | none | |
| NOTIFIED | the device to inform after a nudge | `nudge-timeout` 30s | back to PENDING, nudged again after `retry-backoff` × attempt; UNREACHABLE after `max-nudge-attempts` (3). Safe: a nudge has no side effect. |
| DOWNLOAD_SENT | ACCEPTED / REJECTED | `ack-timeout` 30s | UPGRADING. Download is never re-sent: the device may already be flashing. |
| UPGRADING | target version, TransferComplete, or BOOT | `upgrade-timeout` 10m | TIMED_OUT |

- **In flight** (counts against `maxConcurrent`): NOTIFIED, DOWNLOAD_SENT, UPGRADING.
- **Final:** SUCCEEDED and FAILED. TIMED_OUT and UNREACHABLE are final for the campaign (it can
  complete), but late evidence can still move them to SUCCEEDED or FAILED.
- **Failure reasons:** `REJECTED_<reason>`, `FAULT_<code>`, `VERSION_MISMATCH` (TransferComplete 0
  but not the target version), `BOOTED_OLD_VERSION`, `UPGRADE_TIMEOUT`, `NO_CONTACT`.
- `DeviceState.next()` also allows PENDING → FAILED/UNREACHABLE and UNREACHABLE → FAILED, but no code
  path uses them: a failure needs a `commandKey`, which only exists after DOWNLOAD_SENT.

## Decisions and trade-offs

- **No TransferComplete:** the reported version is evidence. Target version means success. A `BOOT`
  on the old version means failure. Other events with the old version are ignored, because delayed
  duplicates carry it. A device that power-cycles mid-download is therefore counted as failed.
- **Late TransferComplete** after a BOOT-based failure keeps the state and records the fault code.
- **Retries:** nudges are retried with backoff. Download is never re-sent, since the device may be
  flashing. The cost: if the inform response is lost, the device times out without upgrading.
- **Duplicates:** terminal states ignore repeats; `commandKey` correlates reports. `BUSY` rejections
  are ignored because they refer to a command already running.
- **Failure rate:** `(FAILED + TIMED_OUT) / (SUCCEEDED + FAILED + TIMED_OUT)`. UNREACHABLE devices
  never got the image, so they are excluded.
- **Halt:** stops new dispatches; upgrades already started finish. Resume counts only new outcomes.
- **Restart:** state and timers are in MySQL. With several replicas, nginx sends requests to the
  others while one restarts. A callback lost by a replica that dies mid-request is not retried (the
  simulator does not retry, and nginx does not re-send POSTs); the next periodic inform recovers
  successes.
- **Several instances, one writer at a time:** a single global Redis lock keeps the engine's rules
  simple and exact. The cost is that operations do not run in parallel: replicas add availability,
  not write throughput. See `SCALING.md` for partitioning beyond that.
- **Persistence:** each state change is its own MySQL transaction (a merge: SELECT then UPDATE),
  followed by a few pipelined Redis writes. Creating a campaign inserts all its devices in one
  batched transaction. Reads come from Redis; MySQL is read only to rebuild it.
- **Not included:** authentication and TLS on any endpoint.

## Metrics (`/actuator/prometheus`)

See *Watch a campaign on the dashboard* for Grafana and Prometheus. The dashboard is defined in
`monitoring/grafana/dashboards/fwc.json`; after editing it, run `docker compose restart grafana`.
Prometheus and Grafana keep no data between `down` and `up`, and request counters restart from zero
with the replica that counts them.

Prometheus scrapes every replica separately (Docker DNS, `monitoring/prometheus.yml`). Request
counters are per replica, so the dashboard sums them. `fwc_devices` comes from the shared Redis
state, so every replica reports the same values and the dashboard takes the max.

Metric names:

- `http_server_requests_seconds_count` by uri, status, outcome (inbound)
- `fwc_outbound_requests_total` by endpoint, status, outcome
- `fwc_devices` by state
