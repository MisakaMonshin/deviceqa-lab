# 测试计划与用例矩阵（DeviceQA-Lab）

## 1. 测试策略与分层

| 层级 | 工具 | 覆盖重点 | 数据隔离 |
| :--- | :--- | :--- | :--- |
| 单元与服务层 | JUnit 5 + H2 (`MODE=MySQL`) | 阈值边界、事务回滚、可注入 `Clock` 心跳超时、传感器异常 | 每次 `@BeforeEach` 清表 |
| API 契约层 | MockMvc (`@WebMvcTest`) | HTTP 状态码、JSON 校验体、模拟 `DataAccessException` 返回 `503` 无敏感泄露 | Mockito 隔离 |
| 人工接口测试 | Postman v2.1 Collection | 可在面试/答辩现场一键回放 9 条请求断言；另配 `test_postman_contract_replay.py` 自动化实库回放 01–09 | `sim-postman-01` / `qa-test-postman-*` |
| 实库集成回归 | Python `pytest` + `httpx` + `pymysql` | 真实 MySQL 8.4 持久化核对、唯一约束、断线重连、离线缓存补发、Postman 01–09 回放与 CS-01～03 压测 | `qa-test-*` 自动清理 |
| 固件契约静态校验 | `test_firmware_contract_static.py`（离线 CI） | 校验 `esp32s3_aht20_client.ino`/`config.example.h`/`platformio.ini` 字段、无 BOM 与凭证隔离（不代表已编译烧录） | 静态文件只读 |
| 数据库人工审计 | Navicat + `sql/03_qa_verification_queries.sql` | 8 条对账 SQL（漏报/误报/来源隔离/重复序号/外键） | 只读查询 |
| Phase 4 只读 AI | `scripts/ollama_triage.py` + `run_ollama_triage_demo.ps1` | 本地 `qwen3:0.6b` 脱敏归类与 `RULE_CONFLICT` 确定性回退（`reports/ollama_triage_live_verification.json`） | 严格只读 |
| 真机联调（Phase 3） | ESP32-S3 + AHT20（待到货） | USB 供电、I2C 异常、Wi-Fi 断线恢复 | 专属 `HARDWARE_ESP32S3` |

## 2. 核心测试用例矩阵

| 用例编号 | 类别 | 输入 / 操作 | 预期结果（API + DB） | 自动化覆盖 |
| :--- | :--- | :--- | :--- | :--- |
| TC-01 | 正常 | `GET /api/v1/health` | `200`, `status=UP`, `database=UP`, 含 `MySQL` | pytest / Postman |
| TC-02 | 正常 | 注册 `SIMULATED` 设备 | `201`, `status=NEVER_SEEN`, 入库 1 行 | JUnit / MockMvc / pytest / Postman |
| TC-03 | 异常 | 重复注册相同 `deviceId` | `409`, `DEVICE_ALREADY_EXISTS` | JUnit |
| TC-04 | 正常 | 正常温湿度上报（24.65°C, 53.20%） | `201`, 无告警，`ONLINE`，DB 字段一致 | pytest |
| TC-05 | 边界值 | AHT20 物理极值 `(-40, 0)` 和 `(85, 100)` | `201` 接受，按阈值触发 4 条越限告警 | pytest |
| TC-06 | 边界值 | 恰好等于阈值 `30.00°C` / `80.00%` | `201`，`triggeredAlerts=[]`（严格开区间） | JUnit / pytest / Postman |
| TC-07 | 边界值 | 越限 `+0.01`（`30.01°C` / `24.99%`） | `201`，生成 `WARN` 告警 | JUnit / pytest / Postman |
| TC-08 | 等价类 | 越限 `+5.00°C`（`35.00°C`） | `201`，生成 `CRITICAL` 告警 | JUnit / pytest |
| TC-09 | 无效参数 | 空 `deviceId` / `seqNo=0` / 非法 `sourceType` | `400`, `VALIDATION_ERROR` / `INVALID_REQUEST` | MockMvc / pytest |
| TC-10 | 无效参数 | 超 AHT20 量程（`-40.01` / `85.01`） | `400`, `OUT_OF_PHYSICAL_RANGE`，DB 0 行新增 | JUnit / pytest / Postman |
| TC-11 | 无效参数 | `rawStatus=OK` 但温度为 `null` | `400`, `MISSING_MEASUREMENT` | pytest |
| TC-12 | 隔离性 | 向 `SIMULATED` 设备上报 `HARDWARE_ESP32S3` | `400`, `SOURCE_TYPE_MISMATCH` | JUnit / pytest / Postman |
| TC-13 | 异常 | 向未注册设备上报遥测 | `404`, `DEVICE_NOT_FOUND` | pytest |
| TC-14 | 幂等 | 同一 `(deviceId, seqNo)` 重复上报 2 次 | 第 1 次 `201`，第 2 次 `409 DUPLICATE_SEQ_NO`，DB 仅 1 条遥测 + 1 条告警 | JUnit / MockMvc / pytest / Postman |
| TC-15 | 状态机 | 静默 `timeout` 秒 vs `timeout+1` 秒 | `timeout` 仍 `ONLINE`，`timeout+1` 转 `OFFLINE` 且轮询多次仅 1 条 `OPEN` 离线告警 | JUnit / pytest |
| TC-16 | 恢复 | `OFFLINE` 后上报新 `seqNo` | 立即恢复 `ONLINE` | JUnit / pytest |
| TC-17 | 容错 | 客户端发往不可达端口超时后恢复 `flush_queue()` | 失败帧入本地队列，恢复后 `201` 补发，重发返回 `409` 且 DB 仅 1 行 | pytest |
| TC-18 | 硬件异常 | 上报 `rawStatus=SENSOR_CRC_ERROR`, 温湿度为 `null` | `201`，触发 `CRITICAL` 级 `SENSOR_FAULT` 告警 | JUnit / pytest |
| TC-19 | 告警闭环 | `POST /api/v1/alerts/{id}/ack` | `200`，状态改为 `ACKED`，DB 写入 `acked_at` | JUnit / pytest / Postman |
| TC-20 | 数据库故障 | 模拟 `DataAccessException` / 停 MySQL | `503 DB_UNAVAILABLE`，响应无 SQL/密码泄露 | MockMvc + 演练手册 |
| TC-21 | 真机联调 | ESP32-S3 + AHT20 实测 | **`[待 Phase 3 硬件到货后执行]`** | 未执行 |
