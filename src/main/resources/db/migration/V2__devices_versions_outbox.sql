-- Hibernate created these as MySQL ENUMs on older databases; plain strings on new ones.
ALTER TABLE campaigns MODIFY status VARCHAR(32) NOT NULL;
ALTER TABLE device_upgrades MODIFY state VARCHAR(32) NOT NULL;

-- Scheduler: next devices to dispatch, expired timers and counts per state, per campaign.
CREATE INDEX ix_upgrades_dispatch ON device_upgrades (campaign_id, state, attempts, device_id);
-- Device callbacks: a device's upgrades in every campaign.
CREATE INDEX ix_upgrades_device ON device_upgrades (device_id);
CREATE INDEX ix_campaigns_status ON campaigns (status, created_at);

-- Every known device and the version it last reported. active_campaign_id is the device's claim:
-- one column can hold one campaign, so a device is never upgraded by two campaigns at once.
CREATE TABLE devices (
    device_id          VARCHAR(255) NOT NULL PRIMARY KEY,
    firmware_version   VARCHAR(255),
    previous_version   VARCHAR(255),
    version_changed_at BIGINT,
    last_seen_at       BIGINT,
    active_campaign_id VARCHAR(255)
);
CREATE INDEX ix_devices_version ON devices (firmware_version);
CREATE INDEX ix_devices_campaign ON devices (active_campaign_id);

-- One row per version change.
CREATE TABLE device_version_history (
    id               BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id        VARCHAR(255) NOT NULL,
    firmware_version VARCHAR(255) NOT NULL,
    previous_version VARCHAR(255),
    source           VARCHAR(64) NOT NULL,
    changed_at       BIGINT NOT NULL
);
CREATE INDEX ix_version_history_device ON device_version_history (device_id, id);

-- Transactional outbox: events are committed with the change they describe, then relayed to Kafka.
CREATE TABLE outbox (
    id         BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    topic      VARCHAR(128) NOT NULL,
    msg_key    VARCHAR(255) NOT NULL,
    payload    TEXT NOT NULL,
    created_at BIGINT NOT NULL
);

-- One row per cluster-wide singleton job; whoever locks the row runs the job.
CREATE TABLE job_locks (
    name VARCHAR(64) NOT NULL PRIMARY KEY
);
INSERT INTO job_locks (name) VALUES ('outbox-relay');

-- Devices of campaigns created before this version. Unfinished upgrades keep their claim.
INSERT INTO devices (device_id, active_campaign_id)
SELECT u.device_id,
       MAX(CASE WHEN c.status <> 'COMPLETED' AND u.state IN ('PENDING', 'NOTIFIED', 'DOWNLOAD_SENT', 'UPGRADING')
                THEN u.campaign_id END)
FROM device_upgrades u JOIN campaigns c ON c.id = u.campaign_id
GROUP BY u.device_id;
