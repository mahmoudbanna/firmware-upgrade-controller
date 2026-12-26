# Campaign and device update flow

How a campaign and its devices move through the controller, from creation to completion.

## Where things run

```
Operator ──▶ Web UI ──▶ nginx (api) ──▶ API instances ──▶ MySQL (state + outbox)
Devices ──inform / command-response──▶ nginx ─┘                 │
                                                    Scheduler ◀─┘ relay outbox ──▶ Kafka
Kafka ──▶ Scheduler (new campaign: tick now)                       Scheduler ──nudge──▶ devices
Kafka ──▶ Pinot (analytics)      Kafka ──▶ API instances (live stream to the UI)
```

Every engine operation is one MySQL transaction that locks only the rows it changes: a device
callback locks that device, a tick, pause or resume locks that campaign. The transaction also
writes the event describing the change to the `outbox` table. The scheduler relays the outbox to
Kafka every 200 ms and deletes a row once Kafka has acknowledged it.

## 1. Creating a campaign

`POST /campaigns` → `CampaignController.create`:

1. Checks the request: version, URL and filter are present, `maxConcurrent ≥ 1`, threshold between
   0 and 100.
2. Calls `SimulatorClient.deviceIds(currentVersion)`, which does `GET /devices?version=…` on the
   simulator.
3. Calls `engine.create`. In one transaction it claims every device that no other unfinished
   campaign holds (`devices.active_campaign_id`), saves the campaign as `RUNNING` with those
   devices as `PENDING`, and stores a `CREATED` event. If no device is left, the request fails with
   400 "No eligible devices".
4. The relay publishes the event to `fwc.campaigns`. `CampaignScheduler.onCampaign` receives it,
   and ticks the campaign at once: it reads it from MySQL and dispatches the first devices.

## 2. Device lifecycle

```
            tick: free slot              inform (any event)              ACCEPTED
 PENDING ───────────────▶ NOTIFIED ──────────────────────▶ DOWNLOAD_SENT ─────────▶ UPGRADING
    ▲   nudge timeout 30s,   │  ▲                              │   ack timeout 30s ──▶   │
    └── attempts < 3 ────────┘  │                              │   (ACK_MISSING)          │
         attempts ≥ 3 ─▶ UNREACHABLE (NO_CONTACT)              │                          │
                                                   REJECTED ─▶ FAILED      upgrade timeout 10m ─▶ TIMED_OUT
                                                                                          │
                       TransferComplete ok / inform on target version ─▶ SUCCEEDED ◀───────┘
                       TransferComplete fault / BOOT on old version   ─▶ FAILED
```

The allowed transitions are defined in `DeviceState.next()`. `TIMED_OUT` and `UNREACHABLE` can
still change to `SUCCEEDED` or `FAILED` if evidence arrives late.

### Step by step

| Step | Trigger | Code | Effect |
|---|---|---|---|
| Dispatch | A campaign event from Kafka, and `CampaignScheduler.tick()` every 1s | `tick(id)` | For each RUNNING campaign, in parallel: free slots = `maxConcurrent` minus devices in flight. Picks `PENDING` devices that the campaign has claimed and whose `notBefore` has passed, fresh devices before retries, and moves them to `NOTIFIED` (attempts + 1). After the commit, it sends `POST /devices/{id}/connection-request` without waiting for the result. |
| Device wakes up | Simulator answers the nudge with an inform (`CONNECTION_REQUEST`) after 0.2–3s | `inform()` | A `NOTIFIED` device in a RUNNING campaign gets a new `commandKey` and moves to `DOWNLOAD_SENT`. The inform response carries a `DOWNLOAD` command. A periodic inform works too. |
| Device answers the Download | `POST /devices/{id}/command-response` | `commandResponse()` | Matched by `commandKey`. `ACCEPTED` moves it to `UPGRADING`. `REJECTED` moves it to `FAILED` (`REJECTED_<reason>`), except `BUSY`, which is ignored and left to the ack timeout. |
| Outcome | Inform with `TRANSFER_COMPLETE` and/or `BOOT` | `transferComplete()`, then the evidence rules in `inform()` | A TransferComplete with fault 0 on the target version means `SUCCEEDED`. A fault code means `FAILED` (`FAULT_9010`). Any inform reporting the target version means `SUCCEEDED` (`VERSION_CONFIRMED`), even without a TransferComplete. A `BOOT` on the old version while in `DOWNLOAD_SENT` or `UPGRADING` means `FAILED` (`BOOTED_OLD_VERSION`). |
| Timeouts | Every `tick()` | `expire()` | `NOTIFIED` for 30s: back to `PENDING` with backoff of 30s × attempts, or `UNREACHABLE` after 3 attempts. `DOWNLOAD_SENT` for 30s: moves to `UPGRADING`, never re-sent, because the device may already be flashing. `UPGRADING` for 10 minutes: `TIMED_OUT`. |

### Duplicates are harmless

The simulator sends duplicate and late messages on purpose, and each one hits a guard:

- A second inform in `DOWNLOAD_SENT` gets no new command.
- A response with an old or unknown key is ignored.
- A TransferComplete after `SUCCEEDED` is ignored.
- A late fault report after a `BOOT` failure only records the fault code.

### How the simulator profiles map to outcomes

| Profile | What the device does | Ends in |
|---|---|---|
| healthy | Accepts, reboots, sends TransferComplete with fault 0 | `SUCCEEDED` |
| no_tc | Upgrades but sends only `BOOT` on the new version | `SUCCEEDED` (`VERSION_CONFIRMED`) |
| fault | Sends TransferComplete with fault 9010 | `FAILED` (`FAULT_9010`) |
| revert | Sends `BOOT` on the old version | `FAILED` (`BOOTED_OLD_VERSION`) |
| reject | Answers `REJECTED UNSUPPORTED_IMAGE` | `FAILED` |
| offline | Never answers nudges | `UNREACHABLE` after 3 nudges |
| late (5%) | Sends `BOOT` first, TransferComplete 1–10 minutes later | Already decided by the BOOT; the TransferComplete is ignored |

## 3. Campaign lifecycle

`evaluate` runs after every failure and on every tick, before devices are dispatched:

- **HALTED**: the campaign is RUNNING, at least `minSampleSize` (100) outcomes have arrived since
  the last resume, and (FAILED + TIMED_OUT) / outcomes is above `failureThresholdPercent`.
  `UNREACHABLE` doesn't count, because those devices never got the image.
- **COMPLETED**: no device is left in `PENDING`, `NOTIFIED`, `DOWNLOAD_SENT` or `UPGRADING`. Noticed
  by the next tick, so up to a second after the last outcome.

A device that reaches a final state, `TIMED_OUT` or `UNREACHABLE` is released, and another campaign
can claim it. Every status change is published to `fwc.campaigns`.

What pause, halt and resume do:

- **Pause** (`POST /campaigns/{id}/pause`, RUNNING only) and **halt** both call `stop()`. No new
  devices are dispatched, `NOTIFIED` devices go back to `PENDING` with that nudge attempt refunded,
  and upgrades already started run to their outcome.
- **Resume** (`POST /campaigns/{id}/resume`, PAUSED or HALTED only): after a halt, it saves the
  current succeeded and failed counts as a baseline (`baseSucceeded` / `baseFailed`). The failure
  rate then counts only new outcomes, so the campaign doesn't halt again straight away.
- **View** (`GET /campaigns/{id}`): returns counts per state, failure rate and failure reasons.

## 4. Device versions

Every inform records the reported version and the time in `devices` (`trackVersion`). A change adds a
row to `device_version_history` and an event to `fwc.device-versions`. The previous version reported
again within a minute, in anything but a `BOOT`, is a delayed duplicate and is ignored.

## 5. Metrics

Every 2s, `FleetMetrics.refresh()` on each scheduler reads the counts from MySQL and exports
`fwc_devices`, `fwc_campaign_devices`, `fwc_campaign_status`, `fwc_device_versions` and the outbox
gauges. Prometheus scrapes them every 5s, and the Grafana dashboard charts one campaign, chosen in
its **Campaign** dropdown. The README lists all metrics.

## Points worth knowing

- **Two failure rates:** the rate shown by `GET /campaigns/{id}` and by Grafana counts all
  outcomes, but the halt check counts only outcomes since the last resume. After a halt and resume,
  the displayed rate can sit above the threshold while the campaign keeps running.
- **Counts change after completion:** a `TIMED_OUT` or `UNREACHABLE` device can still become
  `SUCCEEDED` or `FAILED` after the campaign is `COMPLETED`. The counts change, but the status
  stays `COMPLETED`.
- **BUSY rejections end in a timeout:** the device goes `DOWNLOAD_SENT` → `UPGRADING` after 30s,
  then `TIMED_OUT` after 10 minutes unless a later inform shows the target version. The Download is
  never re-sent.
- **Every inform is a chance to dispatch:** a periodic inform from a `NOTIFIED` device also gets
  the Download, not only the answer to a nudge.
