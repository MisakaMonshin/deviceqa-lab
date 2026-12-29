# 架构、数据模型与 REST API 说明

## 1. 为什么采用 `JdbcTemplate` 而非重型 ORM？

- 本项目面向本科测试与软硬件联调学习，核心目标是看清 **每条 SQL 到底写了什么、唯一约束在哪一层兜底、事务何时回滚**。
- 使用 Spring `JdbcTemplate` + 显式参数化 SQL：零懒加载黑盒、零隐式 SQL，可直接对照 `sql/03_qa_verification_queries.sql` 在 Navicat 中核对一致性。

## 2. 数据库 ER 与约束设计

- `devices`（设备注册表）：主键 `device_id`，`CHECK` 约束保证 `source_type IN ('SIMULATED','HARDWARE_ESP32S3')`、`temp_min < temp_max`、`hum_min < hum_max`、`heartbeat_timeout_sec BETWEEN 1 AND 3600`。
- `telemetry_records`（遥测表）：外键关联 `devices(device_id)`，核心幂等约束 **`UNIQUE KEY uq_device_seq (device_id, seq_no)`**，防网络重传/重复上报造成脏数据与告警翻倍。
- `alerts`（告警表）：外键关联 `devices(device_id)` 与可空 `telemetry_records(id)`（`DEVICE_OFFLINE` 告警无对应遥测帧）。

## 3. 重复上报的事务边界设计（核心亮点）

`TelemetryService.ingest(...)`（非事务方法）通过 Spring 代理调用独立 Bean `TelemetryTxHelper.ingestTx(...)`（`@Transactional`）：
1. 校验设备存在、校验 `sourceType` 一致、校验 AHT20 物理量程（`OK` 时温度 `[-40, 85]` °C、湿度 `[0, 100]` %RH）；
2. 插入 `telemetry_records`、更新 `devices.last_seen_at`、按开区间阈值插入 `alerts`；
3. 若 `(device_id, seq_no)` 撞上唯一约束，`ingestTx` 抛出 `DuplicateKeyException` 并**干净回滚整个事务**（杜绝“部分写入”或“告警重复”）；
4. 外层非事务方法 `ingest` 捕获异常后查询既有 `existingTelemetryId`，返回 **`409 Conflict`（`errorCode: "DUPLICATE_SEQ_NO"`）**。

> 注意：若把 `@Transactional` 方法放在同一个类里内部 `this.ingestTx(...)` 调用，Spring AOP 代理会失效！这也是本项目单独拆出 `TelemetryTxHelper` 的原因。

## 4. 设备在线/离线状态机

```mermaid
stateDiagram-v2
    [*] --> NEVER_SEEN: POST /api/v1/devices
    NEVER_SEEN --> ONLINE: POST /api/v1/telemetry (首帧到达)
    ONLINE --> ONLINE: 静默时间 <= heartbeatTimeoutSec
    ONLINE --> OFFLINE: 静默时间 > heartbeatTimeoutSec (惰性触发1条OPEN离线告警)
    OFFLINE --> ONLINE: 收到新有效遥测帧
```

## 5. REST API 契约总表

| 方法与路径 | 成功状态 | 错误状态 | 说明 |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/health` | `200` | `503` | 执行真实 `SELECT 1` 探针，DB 宕机返回 `DB_UNAVAILABLE` |
| `POST /api/v1/devices` | `201` | `400`, `409`, `503` | 注册设备（`sourceType` 必填） |
| `GET /api/v1/devices` | `200` | `503` | 列表查询并动态计算 `status` |
| `GET /api/v1/devices/{deviceId}` | `200` | `404`, `503` | 单设备详情与最新遥测 |
| `PUT /api/v1/devices/{deviceId}/thresholds` | `200` | `400`, `404`, `503` | 更新告警阈值与心跳超时 |
| `POST /api/v1/telemetry` | `201` | `400`, `404`, `409`, `503` | 遥测上报、幂等去重与规则告警 |
| `GET /api/v1/devices/{deviceId}/telemetry?limit=100` | `200` | `400`, `404`, `503` | 历史记录倒序（`limit ∈ [1, 500]`） |
| `GET /api/v1/alerts?deviceId=&status=&limit=100` | `200` | `400`, `503` | 告警查询（`limit ∈ [1, 500]`，`status` 非法或 `limit` 越界返回 `400`） |
| `POST /api/v1/alerts/{id}/ack` | `200` | `404`, `503` | 人工确认告警（幂等将 `OPEN` → `ACKED`） |
| `GET /api/v1/qa/latest-report` | `200` | — | 读取 `reports/latest_qa_summary.json`（缺失时诚实返回 `available:false`） |

## 6. 告警触发规则（严格开区间）

- 边界值本身**不告警**：`temp == tempMax`、`temp == tempMin`、`hum == humMax`、`hum == humMin` 均视为安全。
- 超上限：`temp > tempMax` → `TEMP_HIGH`（超 `>= 5.0°C` 为 `CRITICAL`，否则 `WARN`）。
- 低于下限：`temp < tempMin` → `TEMP_LOW`（低于 `>= 5.0°C` 为 `CRITICAL`，否则 `WARN`）。
- 湿度同理（超过/低于阈值 `>= 10.0%RH` 为 `CRITICAL`，否则 `WARN`）。
- `rawStatus` 为 `SENSOR_FAULT` 或 `SENSOR_CRC_ERROR` → 允许温湿度为空，触发 `CRITICAL` 级 `SENSOR_FAULT` 告警。
