-- DeviceQA-Lab 幂等演示种子数据
-- 仅写入明确标注为 SIMULATED 的模拟设备；真机到货后请使用 source_type='HARDWARE_ESP32S3' 单独注册。

USE deviceqa_lab;

INSERT INTO devices (
    device_id, device_name, model, source_type, firmware_version,
    temp_min, temp_max, hum_min, hum_max, heartbeat_timeout_sec,
    last_seen_at, created_at, updated_at
) VALUES
(
    'sim-esp32s3-01',
    '模拟温湿度节点-01（实验室桌面）',
    'ESP32-S3 + AHT20 (SIMULATED)',
    'SIMULATED',
    'sim-0.1.0',
    18.00, 30.00, 30.00, 75.00, 15,
    NULL,
    NOW(3), NOW(3)
),
(
    'sim-esp32s3-02',
    '模拟温湿度节点-02（边界与故障演练）',
    'ESP32-S3 + AHT20 (SIMULATED)',
    'SIMULATED',
    'sim-0.1.0',
    15.00, 32.00, 25.00, 80.00, 15,
    NULL,
    NOW(3), NOW(3)
)
ON DUPLICATE KEY UPDATE
    device_id = devices.device_id;  -- 已有设备保留原始来源及元数据
