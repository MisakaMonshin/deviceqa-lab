"""ESP32-S3 + AHT20 硬件预留固件骨架静态契约校验（离线，不依赖真机或 MySQL）。

诚实声明：仅校验源码/配置模板是否对齐 Backend REST 契约与凭证隔离要求；
不代表固件已通过 PlatformIO 编译、烧录或真机运行验证。
"""

from __future__ import annotations

import re
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parents[2]
FW_DIR = ROOT_DIR / "firmware" / "esp32s3_aht20_stub"
INO_PATH = FW_DIR / "esp32s3_aht20_client.ino"
CONFIG_EXAMPLE_PATH = FW_DIR / "config.example.h"
PLATFORMIO_PATH = FW_DIR / "platformio.ini"
GITIGNORE_PATH = ROOT_DIR / ".gitignore"

REQUIRED_TELEMETRY_KEYS = (
    "deviceId",
    "seqNo",
    "sourceType",
    "temperatureC",
    "humidityPct",
    "batteryMv",
    "rssiDbm",
    "rawStatus",
    "sampledAt",
)


def _read_utf8_no_bom(path: Path) -> str:
    raw = path.read_bytes()
    assert not raw.startswith(b"\xef\xbb\xbf"), f"{path.name} 不应包含 UTF-8 BOM"
    return raw.decode("utf-8")


def test_firmware_files_exist_and_utf8_no_bom() -> None:
    for path in (INO_PATH, CONFIG_EXAMPLE_PATH, PLATFORMIO_PATH):
        assert path.exists() and path.is_file(), f"缺少固件骨架文件: {path}"
        text = _read_utf8_no_bom(path)
        assert "尚未" in text and "验证" in text, f"{path.name} 必须显式声明尚未真机验证"


def test_firmware_matches_backend_rest_contract() -> None:
    ino = _read_utf8_no_bom(INO_PATH)
    assert "/api/v1/devices" in ino
    assert "/api/v1/telemetry" in ino
    assert '"HARDWARE_ESP32S3"' in ino
    assert "0x38" in ino
    assert "SENSOR_FAULT" in ino
    assert "SENSOR_CRC_ERROR" in ino
    assert "409" in ino, "必须显式处理 409 幂等成功出队语义"
    assert '"temperatureC":null' in ino.replace('\\"', '"'), "故障态温湿度必须序列化为 JSON null"
    assert '"humidityPct":null' in ino.replace('\\"', '"'), "故障态湿度必须序列化为 JSON null"
    for key in REQUIRED_TELEMETRY_KEYS:
        assert key in ino, f"固件缺少契约字段: {key}"


def test_firmware_uses_nvs_and_ring_buffer_without_hardcoded_secrets() -> None:
    ino = _read_utf8_no_bom(INO_PATH)
    cfg = _read_utf8_no_bom(CONFIG_EXAMPLE_PATH)
    gitignore = _read_utf8_no_bom(GITIGNORE_PATH)

    assert "#include <Preferences.h>" in ino
    assert "CONFIG_WIFI_SSID" in ino
    assert "CONFIG_WIFI_PASSWORD" in ino
    assert 'YOUR_WIFI_SSID' in cfg
    assert 'YOUR_WIFI_PASSWORD' in cfg
    assert "18088" in cfg, "config.example.h 示例端口应与后端默认端口 18088 一致"
    assert "firmware/esp32s3_aht20_stub/config.h" in gitignore

    # 禁止在 .ino 中直接出现非宏引用的明文 Wi-Fi 密码字面量
    assert not re.search(r'WiFi\.begin\s*\(\s*"[^"]+"', ino), "禁止在 .ino 中硬编码 Wi-Fi SSID"
    assert not re.search(r'#define\s+CONFIG_WIFI_PASSWORD\s+"(?!YOUR_WIFI_PASSWORD")[^"]+"', cfg)
