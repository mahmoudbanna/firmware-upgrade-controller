# Firmware upgrade campaign controller

Upgrades device firmware in campaigns, with live status for every campaign, device and version.
Spring Boot 3 and Java 21, MySQL, Kafka, Apache Pinot, React, Prometheus and Grafana.

## Run

    docker compose up -d --build --wait

| What | Where | Change the port with |
|---|---|---|
| Web UI: create, watch, pause and resume campaigns | http://localhost:3000 | `FRONTEND_PORT` |
| API (nginx in front of the API instances) | http://localhost:8080 | `CONTROLLER_PORT` |
| Grafana, system dashboard | http://localhost | `GRAFANA_PORT` |
| Pinot query console | http://localhost:9001 | `PINOT_PORT` |
| Prometheus | http://localhost:9090 | `PROMETHEUS_PORT` |
| Device simulator, 1000 devices | http://localhost:9000 | `SIMULATOR_PORT` |
| MySQL, Kafka, Pinot SQL | 3306, 9094, 8099 | `MYSQL_PORT`, `KAFKA_PORT`, `PINOT_BROKER_PORT` |

    CONTROLLER_REPLICAS=4 SCHEDULER_REPLICAS=2 docker compose up -d --build --wait   # more instances

The whole stack needs about 3.5 GB of memory in the Docker VM. Upgrading from a version without
Kafka: the database is migrated at startup, and campaigns that are still running continue.

Application without Docker (Java 21+, Maven, and `pip install fastapi uvicorn httpx` for the
simulator), in two terminals. One process then runs both roles, API and scheduler. Pinot reaches
Kafka inside Docker, so analytics work too:

    docker compose up -d --wait mysql kafka pinot
    mvn package && java -jar target/app.jar
    cd simulator && CONTROLLER_URL=http://localhost:8080 uvicorn fw_simulator:app --port 9000
    cd frontend && npm install && npm run dev      # optional: UI on :5173

Create and follow a campaign from the command line:

    curl -XPOST localhost:8080/campaigns -H 'Content-Type: application/json' -d '{"targetVersion":"2.0.0",
      "imageUrl":"http://img/2.0.0.bin","deviceFilter":{"currentVersion":"1.0.0"},
      "maxConcurrent":150,"failureThresholdPercent":20}'
    curl localhost:8080/campaigns/{id}
    curl -XPOST localhost:8080/campaigns/{id}/pause      # or /resume

Tuning parameters are in `src/main/resources/application.yml`.

## API

The first five are what operators and devices already used; paths, bodies and responses are
unchanged. The rest are new and read-only. Lists take `page` and `size`.

| Endpoint | Purpose |
|---|---|
| `POST /campaigns` | create and start a campaign |
| `GET /campaigns/{id}` | status, devices per state, failure rate and reasons |
| `POST /campaigns/{id}/pause`, `/resume` | control it |
| `POST /devices/{id}/inform` | device callback; the answer may carry a Download |
| `POST /devices/{id}/command-response` | device callback |
| `GET /campaigns?status=` | all campaigns with progress |
| `GET /campaigns/{id}/summary` | one entry of that list |
| `GET /campaigns/{id}/devices?state=&search=` | devices of a campaign |
| `GET /devices?version=&search=` | every known device and its version |
| `GET /devices/{id}` | one device: version history and campaigns |
| `GET /versions` | devices per firmware version |
| `GET /analytics/overview?minutes=` | outcomes and version changes over time (Pinot) |
| `GET /analytics/campaigns/{id}` | timeline and time spent per state (Pinot) |
| `GET /stream` | server-sent events: changes as they happen |

## Watch a campaign in Grafana

The UI shows campaigns and devices. The Grafana dashboard also shows the health of the system itself.

**1. Start the stack.** `--wait` returns once every service is ready. Add `-v` to `down` first
if you want to start from an empty database (otherwise earlier campaigns are counted too).

```bash
docker compose down -v                    # optional: clean start
docker compose up -d --build --wait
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
| Campaigns | Status and devices per state of the 20 newest campaigns; the *Campaign* menu at the top picks one to chart |
| Devices per firmware version | The rollout, across the whole fleet |
| System | API and scheduler instances, Pinot, events waiting for Kafka, consumer lag, tick and callback times, memory, database connections |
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
(through nginx, so each request shows one API instance's counters). If port 8080 is taken, start
with `CONTROLLER_PORT=8081` and use 8081 in the commands above.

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

![System architecture: UI, nginx, API instances, schedulers, MySQL, Kafka, Pinot, monitoring](docs/arch-images/system-architecture.png)

One program runs in two roles (`API_ENABLED`, `SCHEDULER_ENABLED`):

- **API instances** answer operators and devices. They keep nothing in memory, so any number can run.
- **Schedulers** run the campaigns: dispatch devices, apply timeouts, relay events to Kafka. One is
  enough; with more, campaigns are spread over them and another takes over if one dies.

How a campaign starts:

1. `POST /campaigns` saves the campaign, claims its devices and stores a "created" event, in one
   MySQL transaction.
2. The relay publishes the event to the Kafka topic `fwc.campaigns`.
3. The scheduler receives it, **reads the campaign from MySQL**, checks which of its devices are
   available, and dispatches up to `maxConcurrent` of them at once. A 1-second timer does the same
   for every unfinished campaign, to refill free slots and apply timeouts.

![One operation: lock rows, write state and event, commit, relay to Kafka](docs/arch-images/engine-operation.png)

The diagrams are in `docs/arch-images/`: PNG and SVG, plus the Mermaid source (`.mmd`) to edit
them. After editing a source, export the PNG and SVG again with any Mermaid renderer.

**What is where**

- **MySQL is the source of truth**: campaigns, device states, versions and the outbox. Everything
  that decides something reads it. Flyway creates and migrates the tables (`db/migration`).
- **Kafka carries what happened**: `fwc.campaigns` (created, status changed), `fwc.device-events`
  (every state change) and `fwc.device-versions`. Consumers: scheduler, Pinot, live stream.
- **Pinot answers questions about the history**: rates over time, time per state, version changes.
  It ingests the topics by itself into `device_events`, `campaign_events` and `device_versions`
  (`resources/pinot`). Events are kept 90 days. If it is down, only the charts are.

**One update per device, many at once**

- A device has one claim (`devices.active_campaign_id`). A campaign takes the free devices when it
  is created and releases each one when it is done with it. Campaigns run in parallel and can
  never hold the same device.
- Each operation locks only the rows of its device or campaign, so callbacks from different
  devices are handled in parallel on all instances. Duplicates of one callback wait for each other.
- Only a tick puts devices in flight, and a campaign is ticked by one scheduler at a time (row
  lock), so `maxConcurrent` is exact.

**Events are never lost.** They are stored in the same transaction as the change (outbox) and
deleted only after Kafka has acknowledged them. While Kafka is down, upgrades continue and events
wait. An event can be delivered twice; Pinot drops repeats by event ID.

**Device versions.** Every inform updates the device's version and last-seen time; each change adds
a row to its history. Devices that never informed come from the simulator's device list. The
previous version reported again within a minute of a change is treated as a delayed duplicate,
unless the event is `BOOT`.

Code layout: `core` (engine and rules; no Spring), `persistence` (SQL), `messaging` (topics, outbox
relay), `scheduler` (ticks, inventory, metrics), `analytics` (Pinot), `simulator` (device client),
`web` (REST, live stream), `frontend/` (UI).

## Logs

`docker compose logs -f controller scheduler`. Each line names the role and instance, followed by
the event and `key=value` fields, so one campaign or device can be followed with `grep`:

    docker compose logs controller scheduler | grep device=GW-BDD640FB0667

| Process | Logged |
|---|---|
| API | campaign created, operator requests with status and time, rejected requests, live clients |
| Device callbacks | every state change with reason and time in the previous state; every version change |
| Scheduler | campaign events received, dispatches with slots used, timeouts, status changes, halts |
| Kafka relay | each campaign event published, device events as a total every 10 s, outage and recovery |
| Pinot, inventory | tables created, down and up again, devices registered |

`LOG_LEVEL=DEBUG` adds a line for every device callback and read request.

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
- **Restart:** state and timers are in MySQL. nginx sends requests to the other API instances while
  one restarts. A callback lost by an instance that dies mid-request is not retried (the simulator
  does not retry, and nginx does not re-send POSTs); the next periodic inform recovers successes.
- **Halting is checked twice:** right after each failure, and before every dispatch. Completion is
  noticed by the next tick, up to a second after the last device.
- **Overlapping campaigns:** a device goes to the campaign that claims it first. A later campaign
  leaves it out and does not pick it up when it becomes free; create another campaign for those.
  A paused or halted campaign keeps its pending devices claimed.
- **Plain SQL instead of JPA:** the engine depends on exactly which rows are locked and on reading
  them after the lock is granted, which a persistence context hides.
- **Redis is gone:** it held a copy of the state and one global lock, which made every instance wait
  for every other. Row locks replace both.
- **Single-node Kafka and Pinot** in `docker-compose.yml`, sized for a laptop. For production,
  replicate both and set `fwc.kafka.replication-factor` and `fwc.pinot.replication`.
- **Not included:** authentication and TLS on any endpoint.

## Metrics (`/actuator/prometheus`)

See *Watch a campaign on the dashboard* for Grafana and Prometheus. The dashboard is defined in
`monitoring/grafana/dashboards/fwc.json`; after editing it, run `docker compose restart grafana`.
Prometheus and Grafana keep no data between `down` and `up`, and request counters restart from zero
with the replica that counts them.

Prometheus scrapes every instance separately (Docker DNS, `monitoring/prometheus.yml`) and labels it
with its `role`. Request counters are per instance, so the dashboard sums them. The fleet gauges are
read from MySQL by the schedulers, so each reports the same values and the dashboard takes the max.

| Metric | Meaning |
|---|---|
| `fwc_devices{state}` | devices per state, all campaigns |
| `fwc_campaign_devices{campaign,target,state}`, `fwc_campaign_status{...,status}` | the 20 newest campaigns |
| `fwc_device_versions{version}` | devices per firmware version |
| `fwc_outbox_pending`, `fwc_outbox_oldest_ms`, `fwc_outbox_published_total{topic}`, `fwc_outbox_errors_total` | events on their way to Kafka |
| `fwc_tick_seconds`, `fwc_tick_errors_total` | scheduling one campaign once |
| `fwc_pinot_up`, `fwc_pinot_rows{table}` | Pinot |
| `kafka_consumer_fetch_manager_records_lag` | events not read yet |
| `fwc_outbound_requests_total{endpoint,status,outcome}` | nudges and device-list calls |
| `http_server_requests_seconds` by uri, status, outcome | requests received |
