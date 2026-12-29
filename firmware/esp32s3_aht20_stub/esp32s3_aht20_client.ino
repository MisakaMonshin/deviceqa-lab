/*
 * 文件：esp32s3_aht20_client.ino
 * 用途：DeviceQA-Lab 真机节点（ESP32-S3 + AHT20）固件骨架
 *
 * ============================================================================
 * [诚实声明] 硬件尚未到货，本固件骨架尚未在真实 ESP32-S3 开发板上编译或烧录验证。
 *   截至 2026-12-29，ESP32-S3 开发板与 AHT20 模块均未到货（见同目录 README.md）。
 *   本文件中的引脚、时序、阈值、队列容量、寄存器流程均为依据 AHT20 数据手册与
 *   后端契约推导的纸面设计，未运行过 pio run，也无任何串口实测输出。
 *   到货后必须按 README.md 的 Phase 3 实测待办逐项验证并修正本文件。
 * ============================================================================
 *
 * 契约来源（逐条对应 simulator/protocol.py 与 README.md）：
 *   - 接线：3V3->VIN、GND->GND、GPIO8=SDA、GPIO9=SCL（I2C 地址 0x38）
 *   - POST /api/v1/devices   （sourceType="HARDWARE_ESP32S3"）
 *   - POST /api/v1/telemetry （200/201/409 均视为幂等成功出队；5xx/网络异常保留队首）
 *   - I2C 失败 / CRC 异常时 temperatureC 与 humidityPct 序列化为 JSON null（绝不写 0.0）
 *   - NTP 未同步时省略 sampledAt，由后端使用 receivedAt 落库（避免写入 1970 占位时间）
 *
 * 供电与安全：
 *   电脑 USB 口 -> ESP32-S3 Type-C 供电；AHT20 VIN 接 3V3，严禁接 5V 或强电。
 */

#include <Arduino.h>
#include <WiFi.h>
#include <HTTPClient.h>
#include <Wire.h>
#include <Preferences.h>
#include <time.h>

/* --------------------------------------------------------------------------
 * 1. 配置头文件（严禁在本文件内硬编码 Wi-Fi 凭证与服务端地址）
 * -------------------------------------------------------------------------- */
#if __has_include("config.h")
#include "config.h"
#else
#error "缺少 config.h：请先把 config.example.h 复制为 config.h，并填写 Wi-Fi SSID/密码与服务端地址。"
#endif

/* --------------------------------------------------------------------------
 * 2. 契约常量（与 simulator/protocol.py、README.md 严格对齐）
 * -------------------------------------------------------------------------- */
static const char* API_PATH_DEVICES   = "/api/v1/devices";
static const char* API_PATH_TELEMETRY = "/api/v1/telemetry";
static const char* SOURCE_TYPE_HARDWARE = "HARDWARE_ESP32S3";

/* --------------------------------------------------------------------------
 * 3. AHT20 硬件常量（README.md 接线表；待到货后 I2C 扫描确认）
 * -------------------------------------------------------------------------- */
static const uint8_t  AHT20_I2C_ADDR    = 0x38;
static const int      PIN_I2C_SDA       = 8;     // GPIO8 -> AHT20 SDA
static const int      PIN_I2C_SCL       = 9;     // GPIO9 -> AHT20 SCL
static const uint8_t  AHT20_CMD_STATUS  = 0x71;  // 读状态字
static const uint8_t  AHT20_CMD_INIT    = 0xBE;  // 初始化（校准）
static const uint8_t  AHT20_CMD_MEASURE = 0xAC;  // 触发一次测量
static const uint8_t  AHT20_STATUS_BUSY = 0x80;  // 状态字 bit7：忙
static const uint8_t  AHT20_STATUS_CAL  = 0x08;  // 状态字 bit3：已校准

/* --------------------------------------------------------------------------
 * 4. 数据结构
 * -------------------------------------------------------------------------- */
enum RawStatus : uint8_t {
  RAW_OK = 0,
  RAW_SENSOR_FAULT = 1,        // I2C 无应答 / 读不到 7 字节 / 传感器仍忙 / 数值非法
  RAW_SENSOR_CRC_ERROR = 2     // CRC-8 校验不通过
};

static const char* rawStatusToString(uint8_t status) {
  switch (status) {
    case RAW_OK:               return "OK";
    case RAW_SENSOR_FAULT:     return "SENSOR_FAULT";
    case RAW_SENSOR_CRC_ERROR: return "SENSOR_CRC_ERROR";
    default:                   return "SENSOR_FAULT";
  }
}

struct TelemetryFrame {
  uint32_t seqNo;
  uint32_t sampledAtEpoch;  // UTC 秒；0 表示 NTP 尚未同步
  float    temperatureC;    // 仅当 rawStatus == RAW_OK 时有效
  float    humidityPct;     // 仅当 rawStatus == RAW_OK 时有效
  int32_t  batteryMv;
  int32_t  rssiDbm;
  uint8_t  rawStatus;
};

/* --------------------------------------------------------------------------
 * 5. 固定大小 RAM 环形离线队列
 *    语义对齐 simulator/protocol.py：FIFO 补发，可重试错误保留队首并停止。
 * -------------------------------------------------------------------------- */
static TelemetryFrame gQueue[CONFIG_OFFLINE_QUEUE_CAPACITY];
static size_t   gQueueHead = 0;
static size_t   gQueueCount = 0;
static uint32_t gDroppedFrames = 0;   // 队列溢出丢弃计数
static uint32_t gRejectedFrames = 0;  // 不可重试 4xx（非 409）隔离丢弃计数

static void queuePush(const TelemetryFrame& frame) {
  if (gQueueCount == CONFIG_OFFLINE_QUEUE_CAPACITY) {
    gQueueHead = (gQueueHead + 1) % CONFIG_OFFLINE_QUEUE_CAPACITY;
    gQueueCount--;
    gDroppedFrames++;
    Serial.printf("[queue] 已满，丢弃最老一帧，累计溢出丢弃=%lu\n",
                  (unsigned long)gDroppedFrames);
  }
  size_t tail = (gQueueHead + gQueueCount) % CONFIG_OFFLINE_QUEUE_CAPACITY;
  gQueue[tail] = frame;
  gQueueCount++;
}

static TelemetryFrame* queuePeek() {
  if (gQueueCount == 0) {
    return nullptr;
  }
  return &gQueue[gQueueHead];
}

static void queuePop() {
  if (gQueueCount == 0) {
    return;
  }
  gQueueHead = (gQueueHead + 1) % CONFIG_OFFLINE_QUEUE_CAPACITY;
  gQueueCount--;
}

/* --------------------------------------------------------------------------
 * 6. NVS 持久化单调递增 seqNo（区间预留策略，掉电不回退、减少闪存擦写）
 * -------------------------------------------------------------------------- */
static Preferences gPrefs;
static uint32_t gSeqNo   = 0;
static uint32_t gSeqHigh = 0;

static void seqNoInit() {
  gPrefs.begin("deviceqa", false);
  gSeqHigh = gPrefs.getUInt("seqHigh", 0);  // 首次上电为 0 -> 第一条 seqNo = 1
  gSeqNo = gSeqHigh;
  Serial.printf("[seq] 上电恢复：seqHigh=%lu\n", (unsigned long)gSeqHigh);
}

static uint32_t nextSeqNo() {
  gSeqNo++;
  if (gSeqNo >= gSeqHigh) {
    gSeqHigh = gSeqNo + CONFIG_SEQ_RESERVE_BLOCK;
    gPrefs.putUInt("seqHigh", gSeqHigh);
  }
  return gSeqNo;
}

/* --------------------------------------------------------------------------
 * 7. AHT20 读取（数据手册流程，尚未真机验证）
 * -------------------------------------------------------------------------- */
static uint8_t aht20Crc8(const uint8_t* data, size_t len) {
  uint8_t crc = 0xFF;
  for (size_t i = 0; i < len; i++) {
    crc ^= data[i];
    for (int bit = 0; bit < 8; bit++) {
      crc = (crc & 0x80) ? (uint8_t)((crc << 1) ^ 0x31) : (uint8_t)(crc << 1);
    }
  }
  return crc;
}

static void aht20Init() {
  delay(40);
  Wire.beginTransmission(AHT20_I2C_ADDR);
  Wire.write(AHT20_CMD_STATUS);
  if (Wire.endTransmission() != 0) {
    Serial.println("[aht20] 状态字读取失败（尚未真机验证）");
    return;
  }
  int got = Wire.requestFrom((uint8_t)AHT20_I2C_ADDR, (uint8_t)1);
  if (got != 1) {
    Serial.println("[aht20] 状态字无数据");
    return;
  }
  uint8_t status = (uint8_t)Wire.read();
  if ((status & AHT20_STATUS_CAL) == 0) {
    Wire.beginTransmission(AHT20_I2C_ADDR);
    Wire.write(AHT20_CMD_INIT);
    Wire.write(0x08);
    Wire.write(0x00);
    Wire.endTransmission();
    delay(10);
    Serial.println("[aht20] 已发送初始化命令");
  }
}

static bool aht20Read(float& temperatureC, float& humidityPct, uint8_t& status) {
  temperatureC = 0.0f;
  humidityPct = 0.0f;

  Wire.beginTransmission(AHT20_I2C_ADDR);
  Wire.write(AHT20_CMD_MEASURE);
  Wire.write(0x33);
  Wire.write(0x00);
  if (Wire.endTransmission() != 0) {
    status = RAW_SENSOR_FAULT;
    return false;
  }
  delay(85);

  uint8_t buf[7] = {0};
  int got = Wire.requestFrom((uint8_t)AHT20_I2C_ADDR, (uint8_t)7);
  if (got != 7) {
    status = RAW_SENSOR_FAULT;
    return false;
  }
  for (int i = 0; i < 7; i++) {
    buf[i] = (uint8_t)Wire.read();
  }

  if (buf[0] & AHT20_STATUS_BUSY) {
    status = RAW_SENSOR_FAULT;
    return false;
  }
  if (aht20Crc8(buf, 6) != buf[6]) {
    status = RAW_SENSOR_CRC_ERROR;
    return false;
  }

  uint32_t humRaw  = ((uint32_t)buf[1] << 12) | ((uint32_t)buf[2] << 4) | (buf[3] >> 4);
  uint32_t tempRaw = (((uint32_t)buf[3] & 0x0F) << 16) | ((uint32_t)buf[4] << 8) | buf[5];
  humidityPct  = (float)humRaw  / 1048576.0f * 100.0f;
  temperatureC = (float)tempRaw / 1048576.0f * 200.0f - 50.0f;

  if (isnan(temperatureC) || isnan(humidityPct) || isinf(temperatureC) || isinf(humidityPct)) {
    status = RAW_SENSOR_FAULT;
    return false;
  }

  status = RAW_OK;
  return true;
}

/* --------------------------------------------------------------------------
 * 8. JSON 构造（对齐 simulator/protocol.py；故障态温湿度严格输出 null）
 * -------------------------------------------------------------------------- */
static String formatFixed(float value, int decimals) {
  char buf[24];
  snprintf(buf, sizeof(buf), "%.*f", decimals, (double)value);
  return String(buf);
}

static String formatSampledAt(uint32_t epoch) {
  time_t t = (time_t)epoch;
  struct tm utc;
  gmtime_r(&t, &utc);
  char buf[24];
  snprintf(buf, sizeof(buf), "%04d-%02d-%02dT%02d:%02d:%02dZ",
           utc.tm_year + 1900, utc.tm_mon + 1, utc.tm_mday,
           utc.tm_hour, utc.tm_min, utc.tm_sec);
  return String(buf);
}

static String buildTelemetryJson(const TelemetryFrame& f) {
  String j = "{";
  j += "\"deviceId\":\"";   j += CONFIG_DEVICE_ID;      j += "\",";
  j += "\"seqNo\":";        j += String(f.seqNo);       j += ",";
  j += "\"sourceType\":\""; j += SOURCE_TYPE_HARDWARE;  j += "\",";

  if (f.rawStatus == RAW_OK) {
    j += "\"temperatureC\":"; j += formatFixed(f.temperatureC, 2); j += ",";
    j += "\"humidityPct\":";  j += formatFixed(f.humidityPct, 2);  j += ",";
  } else {
    j += "\"temperatureC\":null,\"humidityPct\":null,";
  }

  j += "\"batteryMv\":";    j += String(f.batteryMv);   j += ",";
  j += "\"rssiDbm\":";      j += String(f.rssiDbm);     j += ",";
  j += "\"rawStatus\":\"";  j += rawStatusToString(f.rawStatus); j += "\"";
  // NTP 已同步才携带 sampledAt；未同步时省略，让后端以 receivedAt 落库
  if (f.sampledAtEpoch != 0) {
    j += ",\"sampledAt\":\""; j += formatSampledAt(f.sampledAtEpoch); j += "\"";
  }
  j += "}";
  return j;
}

static String buildDeviceJson() {
  String j = "{";
  j += "\"deviceId\":\"";        j += CONFIG_DEVICE_ID;        j += "\",";
  j += "\"deviceName\":\"";      j += CONFIG_DEVICE_NAME;      j += "\",";
  j += "\"model\":\"";           j += CONFIG_DEVICE_MODEL;     j += "\",";
  j += "\"sourceType\":\"";      j += SOURCE_TYPE_HARDWARE;    j += "\",";
  j += "\"firmwareVersion\":\""; j += CONFIG_FIRMWARE_VERSION; j += "\",";
  j += "\"tempMin\":";           j += formatFixed(CONFIG_TEMP_MIN, 1); j += ",";
  j += "\"tempMax\":";           j += formatFixed(CONFIG_TEMP_MAX, 1); j += ",";
  j += "\"humMin\":";            j += formatFixed(CONFIG_HUM_MIN, 1);  j += ",";
  j += "\"humMax\":";            j += formatFixed(CONFIG_HUM_MAX, 1);  j += ",";
  j += "\"heartbeatTimeoutSec\":"; j += String(CONFIG_HEARTBEAT_TIMEOUT_SEC);
  j += "}";
  return j;
}

/* --------------------------------------------------------------------------
 * 9. HTTP 发送与幂等重试语义
 * -------------------------------------------------------------------------- */
static bool httpPostJson(const char* path, const String& body, int& statusOut) {
  statusOut = -1;
  if (WiFi.status() != WL_CONNECTED) {
    return false;
  }
  WiFiClient client;
  HTTPClient http;
  http.setConnectTimeout(CONFIG_HTTP_TIMEOUT_MS);
  http.setTimeout(CONFIG_HTTP_TIMEOUT_MS);
  String url = String(CONFIG_SERVER_BASE_URL) + path;
  if (!http.begin(client, url)) {
    return false;
  }
  http.addHeader("Content-Type", "application/json");
  statusOut = http.POST(body);
  http.end();
  return statusOut > 0;
}

static bool registerDevice() {
  int status = 0;
  if (!httpPostJson(API_PATH_DEVICES, buildDeviceJson(), status)) {
    Serial.println("[reg] 网络失败，稍后重试");
    return false;
  }
  if (status == 200 || status == 201 || status == 409) {
    Serial.printf("[reg] 注册成功或已存在，HTTP=%d\n", status);
    return true;
  }
  Serial.printf("[reg] 注册失败，HTTP=%d\n", status);
  return false;
}

enum SendDisposition : uint8_t {
  SEND_POP_OK = 0,       // 200 / 201 / 409：幂等成功出队
  SEND_RETRY_KEEP = 1,   // 网络异常或 5xx：保留队首并停止本次补发
  SEND_POP_REJECTED = 2  // 不可重试 4xx（非 409）：记账后出队，防止队头阻塞
};

static SendDisposition sendFrame(const TelemetryFrame& f) {
  int status = 0;
  bool netOk = httpPostJson(API_PATH_TELEMETRY, buildTelemetryJson(f), status);

  if (!netOk) {
    Serial.printf("[tx] seq=%lu 网络失败，保留队首等待重试\n", (unsigned long)f.seqNo);
    return SEND_RETRY_KEEP;
  }
  if (status == 200 || status == 201 || status == 409) {
    Serial.printf("[tx] seq=%lu 幂等成功，HTTP=%d\n", (unsigned long)f.seqNo, status);
    return SEND_POP_OK;
  }
  if (status >= 500) {
    Serial.printf("[tx] seq=%lu 服务端错误 HTTP=%d，保留队首等待重试\n",
                  (unsigned long)f.seqNo, status);
    return SEND_RETRY_KEEP;
  }
  gRejectedFrames++;
  Serial.printf("[tx] seq=%lu 不可重试 HTTP=%d，记账隔离并出队（累计=%lu）\n",
                (unsigned long)f.seqNo, status, (unsigned long)gRejectedFrames);
  return SEND_POP_REJECTED;
}

static void flushQueue() {
  while (gQueueCount > 0) {
    if (WiFi.status() != WL_CONNECTED) {
      return;
    }
    TelemetryFrame* head = queuePeek();
    if (head == nullptr) {
      return;
    }
    TelemetryFrame current = *head;
    SendDisposition disp = sendFrame(current);
    if (disp == SEND_RETRY_KEEP) {
      return;
    }
    queuePop();
  }
}

/* --------------------------------------------------------------------------
 * 10. Wi-Fi 与 NTP
 * -------------------------------------------------------------------------- */
static uint32_t gLastWifiAttemptMs = 0;
static bool     gDeviceRegistered  = false;

static void wifiInit() {
  WiFi.mode(WIFI_STA);
  WiFi.persistent(false);
  WiFi.setAutoReconnect(true);
  WiFi.begin(CONFIG_WIFI_SSID, CONFIG_WIFI_PASSWORD);
  Serial.println("[wifi] 正在连接...");
}

static void ensureWiFi() {
  if (WiFi.status() == WL_CONNECTED) {
    return;
  }
  if (millis() - gLastWifiAttemptMs < CONFIG_WIFI_RETRY_INTERVAL_MS) {
    return;
  }
  gLastWifiAttemptMs = millis();
  Serial.println("[wifi] 未连接，尝试重连");
  WiFi.reconnect();
}

static void ntpInit() {
  configTime(0, 0, CONFIG_NTP_SERVER);
}

static uint32_t currentEpochOrZero() {
  time_t now = time(nullptr);
  if (now < (time_t)CONFIG_NTP_MIN_VALID_EPOCH) {
    return 0;
  }
  return (uint32_t)now;
}

/* --------------------------------------------------------------------------
 * 11. 采样入队
 * -------------------------------------------------------------------------- */
static uint32_t gLastSampleMs = 0;

static void sampleAndEnqueue() {
  TelemetryFrame f;
  f.seqNo = nextSeqNo();
  f.sampledAtEpoch = currentEpochOrZero();

  float t = 0.0f;
  float h = 0.0f;
  uint8_t status = RAW_SENSOR_FAULT;
  aht20Read(t, h, status);
  f.rawStatus = status;

  if (status == RAW_OK) {
    f.temperatureC = t;
    f.humidityPct = h;
  } else {
    f.temperatureC = 0.0f;
    f.humidityPct = 0.0f;
  }

  f.batteryMv = CONFIG_BATTERY_MV_PLACEHOLDER;
  f.rssiDbm = (WiFi.status() == WL_CONNECTED) ? (int32_t)WiFi.RSSI() : 0;

  queuePush(f);

  Serial.printf("[sample] seq=%lu status=%s t=%.2f h=%.2f rssi=%ld queue=%u/%u\n",
                (unsigned long)f.seqNo, rawStatusToString(f.rawStatus),
                (double)f.temperatureC, (double)f.humidityPct,
                (long)f.rssiDbm, (unsigned)gQueueCount,
                (unsigned)CONFIG_OFFLINE_QUEUE_CAPACITY);
}

/* --------------------------------------------------------------------------
 * 12. setup / loop
 * -------------------------------------------------------------------------- */
void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("=== DeviceQA-Lab ESP32-S3 + AHT20 骨架启动 ===");
  Serial.println("注意：本固件尚未在真实开发板上编译或烧录验证");

  Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL);
  aht20Init();
  seqNoInit();
  wifiInit();
  ntpInit();
}

void loop() {
  ensureWiFi();

  if (WiFi.status() == WL_CONNECTED && !gDeviceRegistered) {
    gDeviceRegistered = registerDevice();
  }

  if (millis() - gLastSampleMs >= CONFIG_SAMPLE_INTERVAL_MS) {
    gLastSampleMs = millis();
    sampleAndEnqueue();
  }

  if (WiFi.status() == WL_CONNECTED) {
    flushQueue();
  }
}
