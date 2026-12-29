# DeviceQA-Lab · 物联网设备软硬件质量测试平台

![DeviceQA-Lab 仪表盘预览](docs/preview.png)

> 面向 2027 届本科 **软件测试 / AI 产品测试 / 软硬件结合测试** 实习的真实、可复现、可演示小型工程项目。  
> **核心理念**：优先形成系统化测试能力与故障证据，而非堆砌复杂功能；采用透明 `JdbcTemplate` + 原生 HTML/CSS/SVG，确保本科生能读懂、能改、能亲自操作与面试讲清。

> [!IMPORTANT]
> **数据来源诚实声明**：截至 `2026-12-29`，真实 `ESP32-S3 + AHT20` 硬件尚未到货（`hardware_verified: false`）。当前所有设备上报均由 Python 模拟器生成并显式标注 `source_type = "SIMULATED"`，仪表盘与 API 对 `HARDWARE_ESP32S3` 保持严格隔离；**本项目不包含任何编造的硬件实测结果或虚假测试通过数**。

---

## 一、系统架构

```mermaid
flowchart LR
    subgraph DeviceLayer["设备端（可替换接口）"]
        SIM["Python 模拟设备<br/>sourceType: SIMULATED"]
        HW["[Phase 3] ESP32-S3 + AHT20<br/>USB 5V 免焊 / HARDWARE_ESP32S3"]
    end

    subgraph Backend["Java 21 + Spring Boot 3.4.5 (127.0.0.1:18088)"]
        API["REST Controllers<br/>health / devices / telemetry / alerts / qa"]
        SVC["DeviceService / TelemetryService<br/>TelemetryTxHelper (@Transactional)"]
        UI["轻量原生仪表盘<br/>index.html + app.js + SVG"]
    end

    subgraph DataLayer["数据层"]
        DB["MySQL 8.4.13<br/>devices / telemetry_records / alerts"]
        NAV["Navicat Premium Lite 18<br/>SQL 对账与审计"]
    end

    subgraph QALayer["测试与 AI 辅助层"]
        JU["JUnit 5 + MockMvc (H2)"]
        PY["pytest 实库集成 + pymysql"]
        PM["Postman Collection v2.1"]
        AI["[Phase 4 可选] 本地 Ollama<br/>仅日志归类与建议，不做控制"]
    end

    SIM -->|HTTP JSON + 离线补发| API
    HW -.->|同款 HTTP JSON| API
    API --> SVC --> DB
    NAV --> DB
    UI --> API
    JU --> SVC
    PY --> API
    PY --> DB
    PM --> API
    AI -.->|只读建议| API
```

---

## 二、本地开发环境

以下 PowerShell 命令均从仓库根目录 `.` 执行。表中的 `$JAVA_HOME` 等表示环境变量，在 PowerShell 中用 `$env:JAVA_HOME` 这样的形式读取。启动和测试脚本会加载 `scripts/env.ps1` 并覆盖工具路径，首次运行前请核对其中的目录设置。

| 组件 | 目录或版本 | 说明 |
| :--- | :--- | :--- |
| JDK | `$JAVA_HOME` | Microsoft OpenJDK 21 LTS（21.0.13.1+2） |
| Maven | `$MAVEN_HOME` | Maven 3.9.16，使用项目内 `backend/maven-settings.xml` |
| MySQL | `$MYSQL_HOME` | MySQL 8.4.13，本地 `127.0.0.1:3306`，库名 `deviceqa_lab` |
| Navicat | Premium Lite 18 | 执行 `sql/03_qa_verification_queries.sql` 人工复核 |
| Python | 隔离虚拟环境 `./.venv` | 固定版本 `httpx==0.28.1`、`pytest==8.3.5`、`pymysql==1.1.1`、`cryptography==44.0.2` |
| Ollama（Phase 4） | 程序目录 `$OLLAMA_HOME`，模型目录 `$OLLAMA_MODELS` | 本机已装 `v0.40.26` 与 `qwen3:0.6b`（仅只读离线归类与脱敏降级，绝不写库或下发控制指令） |

> 在 Windows 上可参考本机示例 `$env:JAVA_HOME = 'D:\DevTools\Java\jdk-21.0.13.1+2'`，请按实际安装位置调整。

> 数据库连接信息仅存放在未入仓的 `./.env.local`（已被 `.gitignore` 排除），严禁写入代码或提交至 Git。

---

## 三、快速启动与一键验证

### 1. 数据库初始化（首次）
在 Navicat 或 `mysql.exe` 中执行 [01_schema.sql](sql/01_schema.sql) 与 [02_seed_demo.sql](sql/02_seed_demo.sql)。  
若 Windows 下 MySQL 把 `127.0.0.1` 反向解析为 `localhost` 导致 `Access denied for user 'deviceqa'@'localhost'`，请用 `root` 补执行：
```sql
CREATE USER IF NOT EXISTS 'deviceqa'@'localhost' IDENTIFIED BY '你的本地测试密码';
GRANT ALL PRIVILEGES ON deviceqa_lab.* TO 'deviceqa'@'localhost';
FLUSH PRIVILEGES;
```

### 2. 启动后端与轻量仪表盘
```powershell
.\scripts\run_backend.ps1
# 浏览器访问 http://127.0.0.1:18088/
```

### 3. 运行模拟设备场景
```powershell
$py = '.\.venv\Scripts\python.exe'
& $py -B -m simulator.sim_device --scenario normal --count 10
& $py -B -m simulator.sim_device --scenario threshold_breach
& $py -B -m simulator.sim_device --scenario duplicate
& $py -B -m simulator.sim_device --scenario sensor_fault
& $py -B -m simulator.sim_device --scenario timeout_retry
```

### 4. 一键运行全部测试并刷新报告
```powershell
.\scripts\run_all_tests.ps1
```
真实报告输出至 `reports/latest_qa_summary.json` 并自动呈现在仪表盘右侧卡片。

---

## 四、分阶段路线图

- **Phase 1（MVP 已完成并实库验收）**：Python 模拟设备 → Java 21 Spring Boot REST API → MySQL 8.4.13 表结构与唯一约束 → 原生 SVG 仪表盘（真实浏览器 0 报错验收通过）。
- **Phase 2（核心自动化与并发压测已完成）**：测试需求与用例矩阵、JUnit 5 + MockMvc 契约测试、Postman v2.1 集合、pytest 实库一致性回归与 CS-01～03 高并发压测（`reports/concurrency_benchmark.json`）、可复现故障演练手册、最小开源 CI（`.github/workflows/ci.yml` 与 `.env.example`）。
- **Phase 3（纸面固件骨架已就绪，待硬件到货）**：已预留 `esp32s3_aht20_client.ino`、`config.example.h`、`platformio.ini`（含静态契约单测 `test_firmware_contract_static.py`），**尚未编译、烧录或真机实测**。待预焊排针 ESP32-S3 + AHT20 到货后执行低压供电、I2C 通信、断线重连与传感器故障验证（见 `firmware/esp32s3_aht20_stub/README.md`）。
- **Phase 4（本机 `qwen3:0.6b` 只读实测已打通）**：`scripts/env.ps1` 通过 `$OLLAMA_MODELS` 指定模型目录，新增 `scripts/run_ollama_triage_demo.ps1`（临时回环拉起并自动回收）。实测 `6/6` 场景均符合预期（`741–1076 ms`，`warmup=3611.3 ms`，报告见 `reports/ollama_triage_live_verification.json`）：`2` 场景模型直出一致（`DATABASE_ERROR` / `UNKNOWN`），`4` 场景触发 `RULE_CONFLICT` 护栏确定性回退至规则分类，脱敏与防注入全过。

---

## 五、文档索引

- [架构、ER 与 REST API 说明](docs/ARCHITECTURE_AND_API.md)
- [测试计划与用例矩阵](docs/TEST_PLAN_AND_MATRIX.md)
- [缺陷记录与可复现故障演练](docs/DEFECT_AND_FAULT_DRILLS.md)
- [本科生亲手实操与源码导读手册](docs/STUDENT_LEARNING_GUIDE.md)
- [莫宁教学衔接与面试准备提纲](docs/MORNYE_TEACHING_AND_INTERVIEW_BRIEF.md)
- [ESP32-S3 + AHT20 硬件预留契约与固件骨架](firmware/esp32s3_aht20_stub/README.md)
- [Phase 4 Ollama 只读实测脚本](scripts/run_ollama_triage_demo.ps1)（报告：`reports/ollama_triage_live_verification.json`）
