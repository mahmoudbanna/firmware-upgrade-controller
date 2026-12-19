# Run report

**How it was run:** the full stack in Docker on 2026-12-18: nginx in front of **2 controller
replicas**, MySQL as the store, Redis for the shared live state and lock, and the provided simulator.

1000 devices, seed 42, maxConcurrent 150, threshold 20%, minimum sample 100. Shortened timings:
periodic inform 60s, download <= 5s, reboot <= 30s, late extra <= 90s; controller nudge timeout 10s,
ack 15s, upgrade 90s (retry backoff 30s). Faults injected:

- t=30s: replica 1 killed (`kill -9`), started again at t=35s.
- t=45s: campaign paused for 3s, then resumed.
- t=60s: Redis restarted. It has no volume, so all live state was lost.

Completed in 261s, failure rate 11.1% (`(FAILED + TIMED_OUT) / (SUCCEEDED + FAILED + TIMED_OUT)`
= 106 / 952). It never came close to halting.

| State | Count | Reasons |
|---|---|---|
| SUCCEEDED | 846 | |
| FAILED | 104 | 45 fault 9010, 36 rejected, 23 booted old version |
| TIMED_OUT | 2 | upgrade timeout |
| UNREACHABLE | 48 | no contact |

Simulator ground truth: 815 healthy + 33 no_tc, 45 fault, 36 reject, 23 revert, 48 offline; 846
devices on 2.0.0 at the end.

- **Exact matches:** succeeded = devices on 2.0.0 (846), fault 9010 = fault devices (45), rejected
  (36), booted old version = revert (23), unreachable = offline (48).
- **The 2 timeouts** are healthy devices that stayed on 1.0.0, most likely ones whose inform
  response or callback was lost with the killed replica; as documented, Download is never re-sent.
  The earlier single-instance run had 6, because then every callback during the outage was lost.

## Multiple instances

| Check | Result |
|---|---|
| Highest in-flight count, polled every second | **150**: exactly `maxConcurrent`, never above, with both replicas scheduling |
| Status polls through nginx during the kill | 0 failed: nginx sent them to the other replica |
| Inform requests per replica | 2405 and 3162 |
| Right after the Redis restart | full, correct counts: Redis was rebuilt from MySQL |
| MySQL vs Redis counts at the end | identical |
| Lock lease expiries, errors in controller logs | none |

## Pause

At t=45s the pause returned `PAUSED` with 143 devices in flight (only started upgrades); notified
devices went back to PENDING, and resume picked them up again.

## Metrics after the run

Request counters are per replica and restart with it; replica 1's counters started again from zero
after the kill. Device counts (`fwc_devices`) come from Redis and are the same on both replicas:
846 succeeded on each, shown once on the dashboard.

## Surprises

- With a minimum sample of 50, an earlier run **halted** after 142 outcomes (12% at that point, after
  briefly exceeding 20%). Rejections resolve instantly and successes take longer, so early samples
  overstate failure. The minimum is now 100.
- A `kill -9` of one replica costs very few devices now: only requests that replica was handling
  are lost. With a single instance, every callback during the outage was lost (6 timeouts then).

## Reproduce

Shortened timings come from a compose override:

```yaml
services:
  controller:
    environment: { FWC_NUDGETIMEOUT: 10s, FWC_ACKTIMEOUT: 15s, FWC_UPGRADETIMEOUT: 90s }
  simulator:
    environment: { PERIODIC_INFORM_SEC: 60, DOWNLOAD_MAX_SEC: 5, REBOOT_MAX_SEC: 30, LATE_EXTRA_SEC: 90 }
```

    docker compose -f docker-compose.yml -f fast.yml up -d --build --wait
    # create the campaign through localhost:8080, then:
    docker kill -s KILL <project>-controller-1; sleep 5; docker start <project>-controller-1
    # pause, resume, docker compose restart redis, poll GET /campaigns/{id}
