# Running across 5-15 million devices

**Load.** At a 300s inform interval, 15M devices send 50k informs/s. Lengthen and jitter the interval,
and answer devices with no pending work from a cache without touching the database.

**State.** Move to a partitioned store (PostgreSQL sharded by deviceId, or DynamoDB). Replace the
single lock with conditional writes (`UPDATE ... WHERE device_id=? AND version=?`), so any stateless
instance can take any callback.

**Scheduling.** Publish callbacks to Kafka/Kinesis keyed by deviceId. Partition owners run timeouts
from an indexed `next_action_at` column instead of scanning. Allocate concurrency as per-partition
quotas, with limits per region and image server.

**Nudge.** An HTTP call per device depends on reachability through NAT and firewalls. Prefer a
persistent device-initiated channel (MQTT, or USP/TR-369 with its message transports), keeping
periodic inform as the fallback. This needs device firmware support, so keep the nudge for old devices.

**Rollout.** Canary, then waves by model and region, with a failure threshold per cohort over a
sliding window.

**Reporting.** Keep counters updated from state-change events rather than counting rows. Send the
event history to object storage for after-campaign analysis (Athena or similar), keep per-device
current state queryable, and alert on halt, stuck states and callback lag.
