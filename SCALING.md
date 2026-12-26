# Running across 5-15 million devices

What the current design already gives: stateless API instances, row locks per device instead of one
global lock, events through Kafka keyed by device, and analytics that never touch MySQL.

**Load.** At a 300s inform interval, 15M devices send 50k informs/s, and each one writes the
device's last-seen time. Lengthen and jitter the interval, write last-seen at most every few
minutes, and answer devices with no pending work from a cache without touching the database.

**State.** Shard MySQL by device ID, or move device state to a partitioned store such as DynamoDB.
Claims and state changes concern one device, so they stay on one shard.

**Scheduling.** Split a campaign's concurrency into quotas per shard, so shards are ticked in
parallel. Keep counters per state instead of counting rows on every tick. Limit concurrency per
region and image server too.

**Outbox.** One relay moves up to 1000 events per batch. Run one relay per shard, or read the
MySQL binlog with Debezium instead of polling.

**Kafka and Pinot.** Replicate both, raise the partition count, and run Pinot's controller, broker
and server separately, with segments in object storage.

**Nudge.** An HTTP call per device depends on reachability through NAT and firewalls. Prefer a
persistent device-initiated channel (MQTT, or USP/TR-369 with its message transports), keeping
periodic inform as the fallback. This needs device firmware support, so keep the nudge for old devices.

**Rollout.** Canary, then waves by model and region, with a failure threshold per cohort over a
sliding window.
