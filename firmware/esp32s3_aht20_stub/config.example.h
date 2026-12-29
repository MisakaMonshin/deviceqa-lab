/*
 * 文件：config.example.h
 * 用途：固件配置模板。复制为同目录下的 config.h 后填写真实值。
 *
 * [诚实声明] 硬件尚未到货，本固件骨架尚未在真实 ESP32-S3 开发板上编译或烧录验证。
 *   下列数值均为占位或依据 README.md 推导，未经真机实测。
 *
 * 安全要求：
 *   - 严禁把真实 Wi-Fi SSID / 密码提交到仓库；config.h 已被 .gitignore 忽略。
 *   - 字符串值中不得出现引号或反斜杠，否则会破坏 JSON 构造。
 */

#ifndef CONFIG_EXAMPLE_H
#define CONFIG_EXAMPLE_H

/* ---------------- Wi-Fi（必填，勿提交真实凭证） ---------------- */
#define CONFIG_WIFI_SSID      "YOUR_WIFI_SSID"
#define CONFIG_WIFI_PASSWORD  "YOUR_WIFI_PASSWORD"
#define CONFIG_WIFI_RETRY_INTERVAL_MS 5000UL

/* ---------------- 服务端（必填） ---------------- */
// 本骨架仅支持局域网 http（未接 TLS）。默认端口对齐后端 18088。
#define CONFIG_SERVER_BASE_URL "http://your-server-host:18088"
#define CONFIG_HTTP_TIMEOUT_MS 3000

/* ---------------- 设备身份（对齐 README.md 契约） ---------------- */
#define CONFIG_DEVICE_ID        "hw-esp32s3-01"
#define CONFIG_DEVICE_NAME      "ESP32-S3 真机温湿度节点-01"
#define CONFIG_DEVICE_MODEL     "ESP32-S3 + AHT20"
#define CONFIG_FIRMWARE_VERSION "esp32s3-0.1.0"

/* ---------------- 告警阈值 ---------------- */
#define CONFIG_TEMP_MIN 15.0f
#define CONFIG_TEMP_MAX 32.0f
#define CONFIG_HUM_MIN  25.0f
#define CONFIG_HUM_MAX  80.0f
#define CONFIG_HEARTBEAT_TIMEOUT_SEC 15

/* ---------------- 采样与离线队列 ---------------- */
#define CONFIG_SAMPLE_INTERVAL_MS 15000UL
#define CONFIG_OFFLINE_QUEUE_CAPACITY 64
#define CONFIG_SEQ_RESERVE_BLOCK 64

/* ---------------- 时间同步 ---------------- */
#define CONFIG_NTP_SERVER "pool.ntp.org"
#define CONFIG_NTP_MIN_VALID_EPOCH 1700000000UL

/* ---------------- 电池电压占位 ---------------- */
// 若开发板无电池 ADC 电路，仅作占位值，切勿当作真实测量。
#define CONFIG_BATTERY_MV_PLACEHOLDER 3300

#endif  // CONFIG_EXAMPLE_H
