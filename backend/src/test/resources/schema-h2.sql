DROP TABLE IF EXISTS alerts;
DROP TABLE IF EXISTS telemetry_records;
DROP TABLE IF EXISTS devices;

CREATE TABLE devices (
    device_id             VARCHAR(64)    NOT NULL PRIMARY KEY,
    device_name           VARCHAR(128)   NOT NULL,
    model                 VARCHAR(64)    NOT NULL DEFAULT 'ESP32-S3 + AHT20',
    source_type           VARCHAR(32)    NOT NULL,
    firmware_version      VARCHAR(32)    NOT NULL DEFAULT 'sim-0.1.0',
    temp_min              DECIMAL(6, 2)  NOT NULL DEFAULT 15.00,
    temp_max              DECIMAL(6, 2)  NOT NULL DEFAULT 32.00,
    hum_min               DECIMAL(6, 2)  NOT NULL DEFAULT 25.00,
    hum_max               DECIMAL(6, 2)  NOT NULL DEFAULT 80.00,
    heartbeat_timeout_sec INT            NOT NULL DEFAULT 15,
    last_seen_at          TIMESTAMP(3)   NULL,
    created_at            TIMESTAMP(3)   NOT NULL,
    updated_at            TIMESTAMP(3)   NOT NULL,
    CONSTRAINT chk_devices_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_devices_temp_range CHECK (temp_min < temp_max),
    CONSTRAINT chk_devices_hum_range CHECK (hum_min < hum_max),
    CONSTRAINT chk_devices_heartbeat CHECK (heartbeat_timeout_sec BETWEEN 1 AND 3600)
);

CREATE TABLE telemetry_records (
    id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id       VARCHAR(64)   NOT NULL,
    seq_no          BIGINT        NOT NULL,
    source_type     VARCHAR(32)   NOT NULL,
    temperature_c   DECIMAL(6, 2) NULL,
    humidity_pct    DECIMAL(6, 2) NULL,
    battery_mv      INT           NULL,
    rssi_dbm        INT           NULL,
    raw_status      VARCHAR(32)   NOT NULL DEFAULT 'OK',
    sampled_at      TIMESTAMP(3)  NOT NULL,
    received_at     TIMESTAMP(3)  NOT NULL,
    CONSTRAINT uq_device_seq UNIQUE (device_id, seq_no),
    CONSTRAINT fk_telemetry_device FOREIGN KEY (device_id) REFERENCES devices (device_id),
    CONSTRAINT chk_telemetry_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_telemetry_seq_no CHECK (seq_no >= 1),
    CONSTRAINT chk_telemetry_raw_status CHECK (raw_status IN ('OK', 'SENSOR_FAULT', 'SENSOR_CRC_ERROR'))
);

CREATE TABLE alerts (
    id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id       VARCHAR(64)   NOT NULL,
    telemetry_id    BIGINT        NULL,
    source_type     VARCHAR(32)   NOT NULL,
    alert_type      VARCHAR(32)   NOT NULL,
    severity        VARCHAR(16)   NOT NULL,
    measured_value  DECIMAL(8, 2) NULL,
    threshold_value DECIMAL(8, 2) NULL,
    message         VARCHAR(255)  NOT NULL,
    status          VARCHAR(16)   NOT NULL DEFAULT 'OPEN',
    created_at      TIMESTAMP(3)  NOT NULL,
    acked_at        TIMESTAMP(3)  NULL,
    CONSTRAINT fk_alerts_device FOREIGN KEY (device_id) REFERENCES devices (device_id),
    CONSTRAINT fk_alerts_telemetry FOREIGN KEY (telemetry_id) REFERENCES telemetry_records (id),
    CONSTRAINT chk_alerts_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_alerts_severity CHECK (severity IN ('WARN', 'CRITICAL')),
    CONSTRAINT chk_alerts_status CHECK (status IN ('OPEN', 'ACKED')),
    CONSTRAINT chk_alerts_type CHECK (alert_type IN (
        'TEMP_HIGH', 'TEMP_LOW', 'HUM_HIGH', 'HUM_LOW', 'DEVICE_OFFLINE', 'SENSOR_FAULT'
    ))
);

CREATE INDEX idx_telemetry_device_received ON telemetry_records (device_id, received_at DESC);
CREATE INDEX idx_alerts_device_status ON alerts (device_id, status, created_at DESC);
CREATE INDEX idx_alerts_telemetry_id ON alerts (telemetry_id);
