-- DeviceQA-Lab QA 核验 SQL 集合（可直接粘贴进 Navicat 执行）
USE deviceqa_lab;

-- [Q1] 设备当前在线/离线状态动态核验（与后端 DeviceService 规则保持一致）
SELECT
    device_id,
    device_name,
    source_type,
    heartbeat_timeout_sec,
    last_seen_at,
    CASE
        WHEN last_seen_at IS NULL THEN 'NEVER_SEEN'
        WHEN TIMESTAMPDIFF(MICROSECOND, last_seen_at, NOW(3)) > heartbeat_timeout_sec * 1000000 THEN 'OFFLINE'
        ELSE 'ONLINE'
    END AS computed_status
FROM devices
ORDER BY device_id;

-- [Q2] 重复上报审计：预期永远返回 0 行（受 UNIQUE KEY uq_device_seq 保护）
SELECT device_id, seq_no, COUNT(*) AS dup_count
FROM telemetry_records
GROUP BY device_id, seq_no
HAVING COUNT(*) > 1;

-- [Q3] 数据来源隔离审计：统计模拟设备 vs 真机设备的记录与告警量，确保互不混淆
SELECT
    d.source_type,
    COUNT(DISTINCT d.device_id) AS device_count,
    COUNT(DISTINCT t.id) AS telemetry_count,
    COUNT(DISTINCT a.id) AS alert_count
FROM devices d
LEFT JOIN telemetry_records t ON t.device_id = d.device_id
LEFT JOIN alerts a ON a.device_id = d.device_id
GROUP BY d.source_type;

-- [Q4] 超阈值遥测与告警一致性对账（按当前阈值筛选疑似漏报，历史阈值变更后需人工复核）
SELECT t.id, t.device_id, t.seq_no, t.temperature_c, d.temp_max
FROM telemetry_records t
JOIN devices d ON d.device_id = t.device_id
LEFT JOIN alerts a
    ON a.telemetry_id = t.id
   AND a.alert_type = 'TEMP_HIGH'
WHERE t.raw_status = 'OK'
  AND t.temperature_c > d.temp_max
  AND a.id IS NULL;

-- [Q5] 告警反向对账（检查“未超阈值却误报 TEMP_HIGH”的记录，预期 0 行）
SELECT a.id AS alert_id, a.device_id, t.seq_no, t.temperature_c, a.threshold_value
FROM alerts a
JOIN telemetry_records t ON t.id = a.telemetry_id
WHERE a.alert_type = 'TEMP_HIGH'
  AND (a.threshold_value IS NULL OR t.temperature_c <= a.threshold_value);

-- [Q6] 传感器故障告警审计（raw_status != 'OK' 必须对应 SENSOR_FAULT 告警）
SELECT t.id, t.device_id, t.seq_no, t.raw_status, a.id AS alert_id, a.severity
FROM telemetry_records t
LEFT JOIN alerts a ON a.telemetry_id = t.id AND a.alert_type = 'SENSOR_FAULT'
WHERE t.raw_status <> 'OK';

-- [Q7] 物理量程越界脏数据检查（AHT20 量程：温度 [-40, 85]，湿度 [0, 100]，预期 0 行）
SELECT id, device_id, seq_no, temperature_c, humidity_pct, raw_status
FROM telemetry_records
WHERE raw_status = 'OK'
  AND (temperature_c IS NULL OR humidity_pct IS NULL OR temperature_c < -40 OR temperature_c > 85 OR humidity_pct < 0 OR humidity_pct > 100);

-- [Q8] 孤立外键与来源不一致检查（预期 0 行）
SELECT t.id, t.device_id, t.source_type AS telemetry_source, d.source_type AS device_source
FROM telemetry_records t
LEFT JOIN devices d ON d.device_id = t.device_id
WHERE d.device_id IS NULL OR t.source_type <> d.source_type;
