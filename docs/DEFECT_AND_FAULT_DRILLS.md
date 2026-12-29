# 缺陷记录与可复现故障演练手册

## 一、开发与审查期间发现的真实缺陷（持续追加）

| 编号 | 来源 | 现象与影响 | 根因 | 修复与回归验证 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| DQL-001 | Maven 首次编译 (`2026-12-29`) | `DeviceQaApiMockMvcTest` 编译失败（3 处符号未找到） | 误将 `CannotGetJdbcConnectionException` 写为 `org.springframework.dao` 包，实际位于 `org.springframework.jdbc` | 修正 import 并重跑 `mvn test` | 已修复并经 mvn test 验证 |
| DQL-002 | 环境联调 (`2026-12-29`) | 本地 `mysql -h 127.0.0.1 -u deviceqa` 返回 `ERROR 1045: Access denied for user 'deviceqa'@'localhost'` | MySQL 8.4 在 Windows 下把 `127.0.0.1` 反向解析为 `localhost`，仅授权 `'deviceqa'@'127.0.0.1'` 会被拒 | 用户已在 Navicat 补授 `'deviceqa'@'localhost'` 并对齐 `.env.local` 密码；实测连通 `MySQL 8.4.13` | 已修复并经实库 pytest 验证 |
| DQL-003 | 环境联调 (`2026-12-29`) | `.env.local` 读取失败 | 记事本保存时追加了 `.txt` 后缀成为 `.env.local.txt` | 重命名为 `.env.local` 并在 `.gitignore` 同时屏蔽两种命名 | 已修复 |
| DQL-004 | P1 并发 | 多路列表和详情 GET 同时发现超时，可能重复写 DEVICE_OFFLINE | 查 OPEN 与插入未串行化 | 事务内锁设备并复核，列表用 READ_COMMITTED。8 线程 H2 仅一条 | 已修复并经实库回归与压测验证 |
| DQL-005 | P1 时序 | 同设备并发上报可能回写旧心跳或按旧阈值判断 | 读设备后无锁，写入前状态可能变化 | 上报和阈值修改先取同一行锁，接收时间毫秒化并防回退。时钟回拨测试通过 | 已修复并经实库回归与压测验证 |
| DQL-006 | P1 离线 | 静默达 1000000 秒首次查询可能插入失败 | 秒数超出 DECIMAL(8,2) | 超限时数值留空，消息保留完整秒数。H2 静默 14 天用例通过 | 已修复 |
| DQL-007 | P1 阈值 | 注册或 PUT 超范围、过精细区间可被舍入甚至触发 CHECK | 只校验上下界顺序 | 统一限制量程与两位小数。PUT 拒绝及原值保持测试通过 | 已修复 |
| DQL-008 | P1 遥测 | 故障帧携带极值、正常帧多余小数或极端日期可能写失败或告警与存值不符 | 故障绕过量程校验，未适配列精度和日期范围 | 校验所有非空测量，日期两端各留一天时区余量并截至毫秒。CRC 与非法输入测试通过 | 已修复并经实库回归与压测验证 |
| DQL-009 | P1 JSON | 小数序号可能截断，数字可按枚举序号解释来源，空数值字符串可转 null | 默认类型强转 | 禁用标量强转、浮点转整数及数字枚举。空电压、小数信号值拒绝测试通过 | 已修复 |
| DQL-010 | P2 查询 | limit=0、501 或空串被调整为有效值 | 服务截断且 MVC 默认值覆盖空串 | 仅缺省时取 100，告警与历史越界均返回 400。MockMvc 通过 | 已修复 |
| DQL-011 | P1 异常 | 数据库断连时事务开启失败可能返回 500 | 仅处理 DataAccessException | 统一处理 CannotCreateTransactionException。MockMvc 验证 503 且不含内部标记 | 已修复 |
| DQL-012 | P1 模拟器 | 手工指定硬件来源可提交模拟数据 | 协议客户端接受任意来源 | 注册和上报只接受 SIMULATED。MockTransport 确认请求未发出 | 已修复 |
| DQL-013 | P1 缓存 | 补发队首遇 5xx 时后续帧可越过队首 | 失败后继续遍历 | 成功或 409 才出队，失败即停。超时、FIFO、5xx 和 409 测试通过 | 已修复 |
| DQL-014 | P1 脚本 | pytest 失败时汇总成功可能返回零，旧 XML 或摘要可能残留 | 退出码被覆盖，未隔离旧结果 | 保存退出码，运行前清理生成报告，离线也跑单测。PowerShell 语法通过 | 已修复并经全量回归验证 |
| DQL-015 | P2 汇总 | 嵌套套件重复计数，零用例或离线结果易误标实库 | 累计父子节点，环境文案写死 | 只计叶套件，保留运行范围和未执行状态。嵌套 XML 单测通过 | 已修复 |
| DQL-016 | P2 仪表盘 | 无效健康响应显示 UP，缺值产生无效坐标，切换设备可能残留旧图，500 条上限易被当成总量 | 响应与数值检查缺失，旧请求晚到 | 核验健康与报告，过滤非有限值，按设备检查趋势，满页显示 500+。模拟 DOM 验证异常响应、零值与缺值 | 已修复并经真实浏览器验收验证 |
| DQL-017 | P1 种子 | 同 ID 已存在时可能覆盖硬件名称和型号 | 重复键无条件更新元数据 | 冲突时保留原行。静态核对重复键分支 | 已修复并经实库与 Navicat Q1–Q8 审计验证 |
| DQL-018 | P2 SQL | 改阈值后 Q5 误判历史告警，Q7 漏掉正常帧空值 | 使用当前阈值及 NULL 比较 | Q5 改用告警快照，Q7 显式查空，Q4 注明历史局限。静态核对 | 已修复并经实库与 Navicat Q1–Q8 审计验证 |
| DQL-019 | P2 Postman | 连续运行集合发生序号冲突，还可能沿用旧 ACK 目标 | 固定序号与持久化变量 | 注册前生成本轮序号并清空旧 ID，仅保存新建模拟告警 ID；已补 `test_postman_contract_replay.py` 完成静态校验与实库 01–09 顺序回放（GUI Runner / Newman 仍未单独运行） | 已修复并经 pytest 实库 01–09 回放验证 |
| DQL-020 | P2 汇总 (`2026-12-29`) | 实库 pytest 全绿后仪表盘仍显示“未执行实库集成测试” | `summarize_qa_reports.py` 的 `parse_pytest_xml` 在 `total > 0` 时错误地保留了默认 `reason_if_missing` | 改为仅在 XML 缺失时回落默认说明，执行成功时置空 `reason`；`--pytest-reason` 默认空串；补单测覆盖 | 已修复并经 pytest 与 API 核对验证 |
| DQL-021 | P2 性能 (`2026-12-29`) | `CS-03`（40 并发/10 台设备）下 `GET /api/v1/devices` P50 达 `151.743ms`（显著慢于写接口 `54.99ms` 与告警接口 `52.35ms`） | `DeviceService.listDevices()` 对每台设备逐一查最新遥测与 `OPEN` 告警数，产生 `1+2N` N+1 SQL | 在 `TelemetryRepository` / `AlertRepository` 新增批量聚合查询（ANSI SQL 兼容 H2/MySQL），保持按 `device_id ASC` 离线加锁幂等后再执行 2 条批量聚合（热路径固定 3 条 SQL）；MySQL `8.4.13` `EXPLAIN` 实证两条查询分别命中覆盖索引 `idx_telemetry_device_received`（`Using index`）+ `PRIMARY eq_ref` 及 `idx_alerts_device_status`（`Using where; Using index`）；实库 `CS-03` 下 `GET /api/v1/devices` P50 **`151.743→52.219ms`（−65.6%）**、P95 **`187.728→109.218ms`（−41.8%）**、P99 **`225.142→150.932ms`（−33.0%）** | 已修复并经实库压测与 EXPLAIN 验证 |

2026-12-29 最终验证状态：JUnit 5 + H2/MockMvc **19/19** 通过；MySQL `8.4.13` 实库集成 + 离线单测 + Postman 01–09 回放 + 固件静态契约 + CS-01～03 高并发压测 **44/44** 全部通过（零错误、零残留）；Navicat Q1–Q8 审计 SQL 全部通过；真实浏览器可视化验收 **0 console errors / 0 HTTP 4xx-5xx**，完成 `OPEN -> ACKED` 闭环；Phase 4 本地 Ollama `qwen3:0.6b` 实测 `6/6` 符合预期（`2` 直出 + `4` `RULE_CONFLICT` 回退，报告见 `reports/ollama_triage_live_verification.json`）。硬件 `ESP32-S3 + AHT20` 仍待到货，固件骨架仅通过静态契约校验，未进行编译/烧录/真机验证。

---

## 二、4 项可复现故障演练步骤（面试现场演示友好）

### 演练 1：重复上报与幂等防刷告警
1. 确保后端已启动且 `sim-esp32s3-01` 已存在。
2. 运行：`D:\DeviceQA-Lab\.venv\Scripts\python.exe -B -m simulator.sim_device --scenario duplicate --start-seq 501`
3. **预期输出**：第 1 次 `code=201`，第 2 次 `code=409`。
4. 在 Navicat 运行 [03_qa_verification_queries.sql](file:///D:/DeviceQA-Lab/sql/03_qa_verification_queries.sql) 中的 `[Q2]`，预期返回 **0 行**；且 `alerts` 表对 `seq_no=501` 仅 1 条告警。

### 演练 2：断线心跳超时离线 → 重连恢复
1. 注册测试设备或使用 `sim_device`：
   `& D:\DeviceQA-Lab\.venv\Scripts\python.exe -B -m simulator.sim_device --device-id sim-hb-demo --heartbeat-timeout 3 --scenario disconnect_reconnect --start-seq 1`
2. 静默期间调用 `GET http://127.0.0.1:18088/api/v1/devices/sim-hb-demo`，观察状态变为 `OFFLINE` 且刷新多次仅生成 **1 条** `DEVICE_OFFLINE` 告警。
3. 重连帧发出后再次查询，状态恢复 `ONLINE`。

### 演练 3：网络超时与离线缓存队列补发
1. 运行：`& D:\DeviceQA-Lab\.venv\Scripts\python.exe -B -m simulator.sim_device --scenario timeout_retry --start-seq 601`
2. **预期输出**：发往不可达端口 `19999` 触发超时并入队 (`queued=1`)；切回 `18088` 后 `flush_queue()` 返回 `[(601, True, 201)]` 且 `remaining=0`。

### 演练 4：MySQL 停库故障 `503` 验证
1. 保持后端运行，在 Navicat 或终端临时停止测试 MySQL 服务（或将临时后端启动参数指向错误端口 `3399`）：
   ```powershell
   $env:DEVICEQA_DB_PORT = '3399'
   $env:DEVICEQA_DB_URL = 'jdbc:mysql://127.0.0.1:3399/deviceqa_lab?useSSL=false&serverTimezone=Asia/Shanghai'
   $env:DEVICEQA_PORT = '18089'
   D:\DeviceQA-Lab\scripts\run_backend.ps1
   ```
2. 访问 `GET http://127.0.0.1:18089/api/v1/health` 与 `POST /api/v1/telemetry`。
3. **预期结果**：HTTP **`503 Service Unavailable`**，返回结构化 JSON `{"errorCode":"DB_UNAVAILABLE",...}`，**不泄露数据库用户名、密码或 SQL 栈信息**。
