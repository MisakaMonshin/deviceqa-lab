"""pytest 实库集成测试夹具：读取 .env.local，直连本地 MySQL 8.4 与运行中的后端。

严禁打印任何数据库密码；每个测试用例使用独立 qa-test-* 前缀，结束时自动清理。
"""

from __future__ import annotations

import os
import uuid
from pathlib import Path
from typing import Generator

import httpx
import pymysql
import pytest

ROOT_DIR = Path(__file__).resolve().parents[2]
ENV_LOCAL = ROOT_DIR / ".env.local"


def _load_env_file() -> dict[str, str]:
    values: dict[str, str] = {}
    if ENV_LOCAL.exists():
        for raw in ENV_LOCAL.read_text(encoding="utf-8-sig").splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            values[k.strip()] = v.strip()
    return values


def _cfg(key: str, file_env: dict[str, str], default: str = "") -> str:
    return os.environ.get(key) or file_env.get(key) or default


@pytest.fixture(scope="session")
def base_url() -> str:
    return os.environ.get("DEVICEQA_BASE_URL", "http://127.0.0.1:18088").rstrip("/")


@pytest.fixture(scope="session")
def http_client(base_url: str) -> Generator[httpx.Client, None, None]:
    # 显式关闭 trust_env 防止本地回环请求被系统代理拦截
    with httpx.Client(base_url=base_url, trust_env=False, timeout=5.0) as client:
        yield client


@pytest.fixture(scope="session")
def db_conn() -> Generator[pymysql.Connection, None, None]:
    file_env = _load_env_file()
    conn = pymysql.connect(
        host=_cfg("DEVICEQA_DB_HOST", file_env, "127.0.0.1"),
        port=int(_cfg("DEVICEQA_DB_PORT", file_env, "3306")),
        user=_cfg("DEVICEQA_DB_USER", file_env, "deviceqa"),
        password=_cfg("DEVICEQA_DB_PASS", file_env, ""),
        database=_cfg("DEVICEQA_DB_NAME", file_env, "deviceqa_lab"),
        charset="utf8mb4",
        autocommit=True,
        cursorclass=pymysql.cursors.DictCursor,
        connect_timeout=5,
    )
    try:
        yield conn
    finally:
        conn.close()


@pytest.fixture()
def temp_device_id(db_conn: pymysql.Connection) -> Generator[str, None, None]:
    device_id = f"qa-test-{uuid.uuid4().hex[:10]}"
    try:
        yield device_id
    finally:
        with db_conn.cursor() as cur:
            cur.execute("DELETE FROM alerts WHERE device_id = %s", (device_id,))
            cur.execute("DELETE FROM telemetry_records WHERE device_id = %s", (device_id,))
            cur.execute("DELETE FROM devices WHERE device_id = %s", (device_id,))


def register_device(
    client: httpx.Client,
    device_id: str,
    *,
    source_type: str = "SIMULATED",
    temp_min: float = 15.0,
    temp_max: float = 30.0,
    hum_min: float = 25.0,
    hum_max: float = 80.0,
    heartbeat_timeout_sec: int = 15,
) -> httpx.Response:
    return client.post(
        "/api/v1/devices",
        json={
            "deviceId": device_id,
            "deviceName": f"QA Auto {device_id}",
            "model": "ESP32-S3 + AHT20 (SIMULATED)",
            "sourceType": source_type,
            "firmwareVersion": "pytest-0.1.0",
            "tempMin": temp_min,
            "tempMax": temp_max,
            "humMin": hum_min,
            "humMax": hum_max,
            "heartbeatTimeoutSec": heartbeat_timeout_sec,
        },
    )
