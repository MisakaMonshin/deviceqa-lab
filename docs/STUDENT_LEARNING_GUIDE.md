# 本科生亲手实操与源码导读手册

> 目标：不把复杂性藏在 AI 生成的代码里——按下面 4 步亲手走一遍，你就能在面试里把每一层讲透。

## 第 1 课：用 Navicat 看懂三张表与约束（约 15 分钟）
1. 打开 Navicat Premium Lite 18，连接本地 MySQL `deviceqa_lab`。
2. 依次运行 `sql/01_schema.sql` 与 `sql/02_seed_demo.sql`。
3. 右键 `telemetry_records` → 设计表 → 查看 **索引** 里的 `uq_device_seq (device_id, seq_no)`：想清楚“为什么前端防重不够，数据库唯一索引才是最后一道防线？”。
4. 运行 `sql/03_qa_verification_queries.sql` 中的 `[Q1]`–`[Q8]`，亲手验证每条对账查询的业务含义。

## 第 2 课：读懂后端核心 4 个文件（约 30 分钟）
按请求流向顺着读，只看这 4 个文件就够掌握全局：
1. `TelemetryController.java`：接收 JSON，触发 `@Valid` 参数注解校验。
2. `TelemetryService.java`：外层非事务方法，专门捕获 `DuplicateKeyException` 并返回 `409`。
3. `TelemetryTxHelper.java`：真正的 `@Transactional` 事务体（思考：为什么不写回 `TelemetryService`？答案：防止 Spring 同类自调用导致事务注解失效！）。
4. `GlobalExceptionHandler.java`：统一把异常翻译成 `400/404/409/503`，同时屏蔽敏感信息。

## 第 3 课：用 Postman 与模拟器做一次“测试工程师验收”（约 20 分钟）
1. 打开 Postman → Import 导入 `tests/postman/DeviceQA-Lab.postman_collection.json` 和 `DeviceQA-Lab.local.postman_environment.json`。
2. 选择右上角 `DeviceQA-Lab Local` 环境，点击 **Run collection**，观察 9 条请求断言是否全绿。
3. 故意把 `06 - Invalid Out-of-Range Temp` 的温度改成 `85.00` 再跑一次：看它为什么从 `400` 变成 `201`（体会**边界值**测试的威力）。

## 第 4 课：Phase 3 硬件到货预习清单（免焊安全）
1. 到货确认：ESP32-S3（预焊排针 + Type-C）、AHT20（预焊排针）、母对母杜邦线 4 根。
2. **先断电接线**，核对 `3V3→VIN`、`GND→GND`、`GPIO8→SDA`、`GPIO9→SCL` 绝不反接后，再插电脑 USB。
3. 其余联调步骤见 `firmware/esp32s3_aht20_stub/README.md`。
