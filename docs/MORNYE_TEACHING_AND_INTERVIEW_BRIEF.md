# 莫宁交接包：教学衔接与面试准备提纲

> 分工说明：洛瑟菈与学院负责 `D:\DeviceQA-Lab` 工程实现、自动化测试与盲审；**莫宁负责后续基于本项目的教学讲解、简历提炼与 2027 届面试模拟**。

## 一、本项目补足的作品集短板
- 此前作品集偏 Python（`compute-slot-qa`、`scene-replay`、`apply-check`、`eval-protocol-kit`），本项目正式补齐 **Java 21 + Spring Boot + MySQL 8.4 + Navicat + Postman** 传统测开/软硬件结合测试栈，并与未来 `ESP32-S3 + AHT20` 形成闭环。
- 严格区分 **`SIMULATED` 模拟设备** 与 **`HARDWARE_ESP32S3` 真机待到货**，避免简历夸大。

## 二、建议莫宁重点带阿漂讲透的 8 个高频面试追问
1. **“重复上报你怎么测的？数据库和后端各自做了什么？”**
   - 答案锚点：数据库 `UNIQUE KEY uq_device_seq (device_id, seq_no)` + Spring `TelemetryTxHelper` 独立 `@Transactional` Bean 防同类自调用 + 外层捕获 `DuplicateKeyException` 返回 `409 DUPLICATE_SEQ_NO`；已在 MySQL 8.4.13 上实测 **CS-01（30 并发同 seq）恰 1 条 `201` + 29 条 `409`、`error_rate=0.0`**。
2. **“为什么边界值测 `30.00` 和 `30.01`，还要测 `-40.00` 和 `85.00`？”**
   - 答案锚点：区分两类边界——业务告警阈值开区间（`30.00` 安全、`30.01` 告警）与 AHT20 传感器物理量程闭区间（`[-40, 85]` 合法、`-40.01`/`85.01` 非法返回 `400`）。
3. **“设备断线重连你怎么设计自动化测试？”**
   - 答案锚点：后端用可注入 `Clock` 单元测试（0 秒等待）+ 实库 1s 最小心跳测试（验证 `OFFLINE` 单条幂等告警与恢复 `ONLINE`）；模拟器用本地 FIFO 离线队列缓存超时帧，恢复后按原 `seqNo` 补发并验证幂等 `409`。
4. **“如果 MySQL 挂了，接口会报 500 泄露账号密码吗？”**
   - 答案锚点：`GET /api/v1/health` 真实执行 `SELECT 1`；`GlobalExceptionHandler` 捕获 `DataAccessException` 统一返 `503 DB_UNAVAILABLE`，屏蔽 SQL/主机/凭据。
5. **“没有硬件之前，怎么保证模拟结果和真机不会混？”**
   - 答案锚点：全表 `source_type` 字段 + `CHECK` 约束 + 后端 `SOURCE_TYPE_MISMATCH` 强制校验 + 仪表盘显式双徽章隔离。
6. **“如果接入 Phase 4 本地 Ollama，AI 在测试平台里能干什么、不能干什么？”**
   - 答案锚点：已落地纯离线只读原型 `scripts/ollama_triage.py` 并打通本机 `qwen3:0.6b`（`v0.40.26`）实测（`scripts/run_ollama_triage_demo.ps1`），仅做日志脱敏归类与白名单建议，绝不参与设备控制、阈值判定、自动 ACK 或安全决策。真实 6 场景实测 **`6/6` 符合安全预期**（`741–1076 ms`，`warmup=3611.3 ms`，报告见 `reports/ollama_triage_live_verification.json`）：`DATABASE_ERROR` / `UNKNOWN` 由模型直出一致，其余 4 项（含 `SENSOR_CRC_ERROR` 脱敏、`DUPLICATE_SEQ_NO`、`TEMP_HIGH` 与 Prompt Injection）触发 **`RULE_CONFLICT` 护栏确定性回退**——恰好证明小模型不可盲信、确定性护栏不可或缺。
7. **“高并发压测结果怎么跟 SQLite 对比？”**
   - 答案锚点：实测 MySQL 8.4.13 + HikariCP（10 连接）`CS-03`（40 并发混合读写 1000 请求，10 台设备）零错误；`DQL-021` 优化后整体 **`P50=52.423ms / P95=119.972ms / P99=173.160ms / max=263.538ms`**（P95 约 P50 的 2.29×，详见 `reports/concurrency_benchmark.json`），较优化前整体 `P50=61.207ms / P95=164.656ms / P99=200.927ms` 显著收窄；相比单写锁 SQLite 历史尾延迟（88×）更平稳。注：刚启动冷池下 `CS-01` P50 约 `247.976ms`，需坦诚区分冷启动与稳态数据。
8. **“压测时你真的定位并修掉过性能瓶颈吗？（`DQL-021` 实战）”**
   - 答案锚点：在 `CS-03` 按接口拆分耗时后发现，`GET /api/v1/devices` P50 高达 **`151.743ms`**（写接口仅 `54.990ms`）。排查源码确认 `DeviceService.listDevices()` 对每台设备逐一查最新遥测与 `OPEN` 告警数，存在 `1+2N` N+1 SQL；随后在 `TelemetryRepository` 与 `AlertRepository` 新增 ANSI SQL 批量聚合查询（保留 `device_id ASC` 离线加锁幂等），并在离线告警落库后再统一聚合（确保新告警计入响应），将热路径 SQL 压为固定 3 条。MySQL `8.4.13` `EXPLAIN` 实证两条批量查询分别命中覆盖索引 `idx_telemetry_device_received`（`Using index`）+ `PRIMARY eq_ref` 与 `idx_alerts_device_status`（`Using where; Using index`）。重跑同参压测后，`GET /api/v1/devices` **P50 `151.743→52.219ms`（−65.6%）、P95 `187.728→109.218ms`（−41.8%）、P99 `225.142→150.932ms`（−33.0%）**，JUnit `19/19`、pytest `44/44` 全绿。

## 三、待真机到货后的简历迭代口径
- 硬件未到货前：只写「模拟设备 + Java/Spring Boot + MySQL 全链路自动化测试平台，预留 ESP32-S3 + AHT20 硬件契约」。
- Phase 3 真实测完后：凭 `reports/phase3_hardware_report.md` 的实测记录补写「真机 USB 低压供电、I2C 异常注入与 Wi-Fi 断线重连验证」。
