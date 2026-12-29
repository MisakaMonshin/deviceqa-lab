# ESP32-S3 + AHT20 硬件接口预留说明（Phase 3 · 待到货后实测）

> **诚实声明**：截至 `2026-12-29`，真实 ESP32-S3 开发板与 AHT20 传感器**尚未到货**。本目录仅预留硬件接线标准与通信契约，**无任何真机实测结果**。

## 1. 安全免焊接线规范（USB 5V 低压供电）

- **供电**：电脑 USB 口 → ESP32-S3 Type-C（严禁接入 220V 强电或未经保护的裸电源）。
- **排针与连接**：选购预焊排针版 ESP32-S3 与预焊排针版 AHT20 模块，使用 **4 根母对母杜邦线免焊连接**：

| ESP32-S3 引脚 | AHT20 引脚 | 说明 |
| :--- | :--- | :--- |
| `3V3` | `VIN` / `VCC` | 3.3V 稳压供电（勿接 5V，防止损伤模块） |
| `GND` | `GND` | 共地 |
| `GPIO8`（可按板型调整） | `SDA` | I2C 数据线 |
| `GPIO9`（可按板型调整） | `SCL` | I2C 时钟线 |

## 2. 后端 REST 契约（与 `simulator/protocol.py` 完全一致）

1. 先注册真机设备（`sourceType` 必须为 `HARDWARE_ESP32S3`，与模拟数据严格隔离）：
   ```json
   POST /api/v1/devices
   {
     "deviceId": "hw-esp32s3-01",
     "deviceName": "ESP32-S3 真机温湿度节点-01",
     "model": "ESP32-S3 + AHT20",
     "sourceType": "HARDWARE_ESP32S3",
     "firmwareVersion": "esp32s3-0.1.0",
     "tempMin": 15.0,
     "tempMax": 32.0,
     "humMin": 25.0,
     "humMax": 80.0,
     "heartbeatTimeoutSec": 15
   }
   ```
2. 周期上报（`seqNo` 掉电后可从时间戳或 NVS 计数器恢复保持单调递增）：
   ```json
   POST /api/v1/telemetry
   {
     "deviceId": "hw-esp32s3-01",
     "seqNo": 1,
     "sourceType": "HARDWARE_ESP32S3",
     "temperatureC": 25.12,
     "humidityPct": 51.34,
     "batteryMv": 3300,
     "rssiDbm": -52,
     "rawStatus": "OK",
     "sampledAt": "2026-12-29T06:00:00Z"
   }
   ```
   - 若 I2C 读取失败或 CRC 校验异常：上报 `rawStatus: "SENSOR_FAULT"` 或 `"SENSOR_CRC_ERROR"`，温湿度字段传 `null`。

## 3. 预留固件骨架（纸面实现 · 尚未编译/烧录验证）

- [esp32s3_aht20_client.ino](esp32s3_aht20_client.ino)：Arduino/PlatformIO 客户端骨架（`GPIO8/9` I2C `0x38`、NVS 区间预留单调 `seqNo`、64 帧定长环形离线队列、`200/201/409` 幂等出队、`5xx`/断网保留队首、不可重试 `4xx` 记账隔离防队头阻塞、`SENSOR_FAULT`/`SENSOR_CRC_ERROR` 温湿度序列化为 JSON `null`、NTP 未同步时省略 `sampledAt`）。
- [config.example.h](config.example.h)：Wi-Fi 与服务端地址模板（默认端口 `18088`）。使用前复制为同目录 `config.h`（已被 `.gitignore` 忽略，严禁提交真实凭证）。
- [platformio.ini](platformio.ini)：PlatformIO 构建配置骨架（`esp32-s3-devkitc-1` + `arduino`）。

> 离线契约单测：`tests/pytest/test_firmware_contract_static.py` 仅验证字段名、端点、无 BOM 编码与凭证隔离，**不代表固件已通过编译、烧录或真机验证**。

## 4. 到货后 Phase 3 实测待办（`[待执行]`）

- [ ] USB 上电检查串口识别与 3.3V 电压稳定性（无明显发热）
- [ ] I2C 扫描确认 AHT20 地址 `0x38`
- [ ] 连续运行 30 分钟采数入库，并与 Python 模拟曲线及参考温湿度计交叉比对
- [ ] 拔掉 SDA/SCL 一根线复现 `SENSOR_FAULT` 告警，插回后验证恢复
- [ ] 断开 Wi-Fi 热点复现 `OFFLINE` 告警，重连后验证本地队列按原 `seqNo` 补发无重复
- [ ] 将全部真实记录归档至 `reports/phase3_hardware_report.md`（标注拍摄时间戳与串口日志片段）
