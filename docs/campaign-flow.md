# Campaign and device update flow

How a campaign and its devices move through the controller, from creation to completion.

## Where things run

```
Operator ──HTTP──▶ nginx (api) ──▶ controller ×2 ──▶ CampaignEngine ──▶ MySQL (source of truth)
Devices (simulator) ──inform / command-response──▶ nginx ─┘          └──▶ Redis (live state + lock)
Scheduler (each instance, every 1s) ──tick()──▶ engine ──nudge──▶ simulator
```

Every public engine method runs under the Redis `EngineLock`, so only one change happens at a time,
even across both controllers. Each write goes to MySQL first and then to Redis. Before writing, the
live state is marked "dirty". If a process dies mid-write, the next operation sees the mark and
reloads Redis from MySQL (`CampaignEngine.write` / `ensureLoaded`).

## 1. Creating a campaign

`POST /campaigns` → `CampaignController.create`:

1. Checks the request: version, URL and filter are present, `maxConcurrent ≥ 1`, threshold between
   0 and 100.
2. Calls `SimulatorClient.deviceIds(currentVersion)`, which does `GET /devices?version=…` on the
   simulator.
3. Calls `engine.create`. That skips any device that is still pending or in flight in another
   unfinished campaign, so a device never runs two upgrades at once. Every remaining device starts
   as `PENDING`. The campaign starts as `RUNNING` and is saved to MySQL and then Redis. If no
   devices are left, the request fails with 400 "No eligible devices".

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
| Dispatch | `Scheduler.tick()` every 1s | `tick()` | For each RUNNING campaign: free slots = `maxConcurrent` minus devices in flight. Picks `PENDING` devices whose `notBefore` has passed, fresh devices before retries, and moves them to `NOTIFIED` (attempts + 1). After the lock is released, it sends `POST /devices/{id}/connection-request` without waiting for the result. |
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

`evaluate(id)` runs after every device change and on every tick:

- **HALTED**: the campaign is RUNNING, at least `minSampleSize` (100) outcomes have arrived since
  the last resume, and (FAILED + TIMED_OUT) / outcomes is above `failureThresholdPercent`.
  `UNREACHABLE` doesn't count, because those devices never got the image.
- **COMPLETED**: no device is left in `PENDING`, `NOTIFIED`, `DOWNLOAD_SENT` or `UPGRADING`.

What pause, halt and resume do:

- **Pause** (`POST /campaigns/{id}/pause`, RUNNING only) and **halt** both call `stop()`. No new
  devices are dispatched, `NOTIFIED` devices go back to `PENDING` with that nudge attempt refunded,
  and upgrades already started run to their outcome.
- **Resume** (`POST /campaigns/{id}/resume`, PAUSED or HALTED only): after a halt, it saves the
  current succeeded and failed counts as a baseline (`baseSucceeded` / `baseFailed`). The failure
  rate then counts only new outcomes, so the campaign doesn't halt again straight away.
- **View** (`GET /campaigns/{id}`): returns counts per state, failure rate and failure reasons.

## 4. Metrics

Every 2s, `CampaignMetrics.refresh()` reads `engine.campaignCounts()` once under the lock. It
exports:

- `fwc_devices{state}`: devices per state across all campaigns
- `fwc_campaign_devices{campaign, state}`: devices per state in each campaign
- `fwc_campaign_status{campaign, status}`: 1 for the campaign's current status

Prometheus scrapes them every 5s, and the Grafana dashboard filters them with its **Campaign**
dropdown.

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
