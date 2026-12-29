-- DeviceQA-Lab 数据库初始化脚本（MySQL 8.4）
-- 字符集统一使用 utf8mb4，时区由后端 JDBC 连接串指定 Asia/Shanghai。

CREATE DATABASE IF NOT EXISTS deviceqa_lab
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;

USE deviceqa_lab;

-- 1. 设备注册表
-- 显式通过 source_type 区分模拟设备 (SIMULATED) 与未来真机 (HARDWARE_ESP32S3)
CREATE TABLE IF NOT EXISTS devices (
    device_id             VARCHAR(64)    NOT NULL COMMENT '设备唯一标识',
    device_name           VARCHAR(128)   NOT NULL COMMENT '设备名称',
    model                 VARCHAR(64)    NOT NULL DEFAULT 'ESP32-S3 + AHT20' COMMENT '设备型号',
    source_type           VARCHAR(32)    NOT NULL COMMENT '数据来源：SIMULATED 或 HARDWARE_ESP32S3',
    firmware_version      VARCHAR(32)    NOT NULL DEFAULT 'sim-0.1.0' COMMENT '固件或模拟器版本',
    temp_min              DECIMAL(6, 2)  NOT NULL DEFAULT 15.00 COMMENT '温度下限告警阈值(°C)，开区间触发',
    temp_max              DECIMAL(6, 2)  NOT NULL DEFAULT 32.00 COMMENT '温度上限告警阈值(°C)，开区间触发',
    hum_min               DECIMAL(6, 2)  NOT NULL DEFAULT 25.00 COMMENT '湿度下限告警阈值(%RH)，开区间触发',
    hum_max               DECIMAL(6, 2)  NOT NULL DEFAULT 80.00 COMMENT '湿度上限告警阈值(%RH)，开区间触发',
    heartbeat_timeout_sec INT            NOT NULL DEFAULT 15 COMMENT '心跳离线判定阈值(秒)',
    last_seen_at          DATETIME(3)    NULL COMMENT '最近一次有效遥测接收时间',
    created_at            DATETIME(3)    NOT NULL COMMENT '注册时间',
    updated_at            DATETIME(3)    NOT NULL COMMENT '最近更新时间',
    PRIMARY KEY (device_id),
    CONSTRAINT chk_devices_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_devices_temp_range CHECK (temp_min < temp_max),
    CONSTRAINT chk_devices_hum_range CHECK (hum_min < hum_max),
    CONSTRAINT chk_devices_heartbeat CHECK (heartbeat_timeout_sec BETWEEN 1 AND 3600)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='物联网测试设备表';

-- 2. 遥测数据表
-- 核心约束：uq_device_seq (device_id, seq_no) 在数据库层兜底防止重复上报造成脏数据或重复告警
CREATE TABLE IF NOT EXISTS telemetry_records (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    device_id       VARCHAR(64)   NOT NULL COMMENT '设备ID',
    seq_no          BIGINT        NOT NULL COMMENT '设备上报单调序号（>=1）',
    source_type     VARCHAR(32)   NOT NULL COMMENT '上报来源（须与设备表一致）',
    temperature_c   DECIMAL(6, 2) NULL COMMENT '温度(°C)，AHT20量程[-40,85]；传感器故障时可空',
    humidity_pct    DECIMAL(6, 2) NULL COMMENT '湿度(%RH)，AHT20量程[0,100]；传感器故障时可空',
    battery_mv      INT           NULL COMMENT '供电电压(mV)',
    rssi_dbm        INT           NULL COMMENT 'Wi-Fi信号强度(dBm)',
    raw_status      VARCHAR(32)   NOT NULL DEFAULT 'OK' COMMENT '传感器状态：OK / SENSOR_FAULT / SENSOR_CRC_ERROR',
    sampled_at      DATETIME(3)   NOT NULL COMMENT '设备端采样时间',
    received_at     DATETIME(3)   NOT NULL COMMENT '后端接收时间',
    PRIMARY KEY (id),
    UNIQUE KEY uq_device_seq (device_id, seq_no),
    KEY idx_telemetry_device_received (device_id, received_at DESC),
    CONSTRAINT fk_telemetry_device FOREIGN KEY (device_id) REFERENCES devices (device_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_telemetry_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_telemetry_seq_no CHECK (seq_no >= 1),
    CONSTRAINT chk_telemetry_raw_status CHECK (raw_status IN ('OK', 'SENSOR_FAULT', 'SENSOR_CRC_ERROR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备遥测记录表';

-- 3. 告警记录表
CREATE TABLE IF NOT EXISTS alerts (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    device_id       VARCHAR(64)   NOT NULL COMMENT '设备ID',
    telemetry_id    BIGINT        NULL COMMENT '关联遥测记录ID（离线告警时为NULL）',
    source_type     VARCHAR(32)   NOT NULL COMMENT '告警来源',
    alert_type      VARCHAR(32)   NOT NULL COMMENT 'TEMP_HIGH/TEMP_LOW/HUM_HIGH/HUM_LOW/DEVICE_OFFLINE/SENSOR_FAULT',
    severity        VARCHAR(16)   NOT NULL COMMENT 'WARN 或 CRITICAL',
    measured_value  DECIMAL(8, 2) NULL COMMENT '触发时实测值',
    threshold_value DECIMAL(8, 2) NULL COMMENT '触发时阈值',
    message         VARCHAR(255)  NOT NULL COMMENT '告警说明',
    status          VARCHAR(16)   NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN 或 ACKED',
    created_at      DATETIME(3)   NOT NULL COMMENT '告警生成时间',
    acked_at        DATETIME(3)   NULL COMMENT '人工确认时间',
    PRIMARY KEY (id),
    KEY idx_alerts_device_status (device_id, status, created_at DESC),
    KEY idx_alerts_telemetry_id (telemetry_id),
    CONSTRAINT fk_alerts_device FOREIGN KEY (device_id) REFERENCES devices (device_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT fk_alerts_telemetry FOREIGN KEY (telemetry_id) REFERENCES telemetry_records (id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_alerts_source_type CHECK (source_type IN ('SIMULATED', 'HARDWARE_ESP32S3')),
    CONSTRAINT chk_alerts_severity CHECK (severity IN ('WARN', 'CRITICAL')),
    CONSTRAINT chk_alerts_status CHECK (status IN ('OPEN', 'ACKED')),
    CONSTRAINT chk_alerts_type CHECK (alert_type IN (
        'TEMP_HIGH', 'TEMP_LOW', 'HUM_HIGH', 'HUM_LOW', 'DEVICE_OFFLINE', 'SENSOR_FAULT'
    ))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='设备告警记录表';
