-- The schema Hibernate used to create. IF NOT EXISTS: databases from before Flyway already have it.
CREATE TABLE IF NOT EXISTS campaigns (
    id                        VARCHAR(255) NOT NULL PRIMARY KEY,
    target_version            VARCHAR(255) NOT NULL,
    image_url                 VARCHAR(255) NOT NULL,
    filter_current_version    VARCHAR(255) NOT NULL,
    max_concurrent            INT NOT NULL,
    failure_threshold_percent DOUBLE NOT NULL,
    status                    VARCHAR(32) NOT NULL,
    base_succeeded            INT NOT NULL,
    base_failed               INT NOT NULL,
    created_at                BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS device_upgrades (
    campaign_id VARCHAR(255) NOT NULL,
    device_id   VARCHAR(255) NOT NULL,
    state       VARCHAR(32) NOT NULL,
    command_key VARCHAR(255),
    attempts    INT NOT NULL,
    state_since BIGINT NOT NULL,
    not_before  BIGINT NOT NULL,
    reason      VARCHAR(255),
    fault_code  INT,
    PRIMARY KEY (campaign_id, device_id)
);
