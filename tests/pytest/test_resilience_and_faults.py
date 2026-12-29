"""断线重连、客户端超时补发、传感器异常与告警一致性实库测试。"""

from __future__ import annotations

import time

import httpx
import pymysql
import pytest

from conftest import register_device
from simulator.protocol import HttpDeviceClient, TelemetryPayload


@pytest.mark.live_db
def test_sensor_fault_creates_critical_alert(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(http_client, temp_device_id).status_code == 201
    resp = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 1,
            "sourceType": "SIMULATED",
            "temperatureC": None,
            "humidityPct": None,
            "rawStatus": "SENSOR_CRC_ERROR",
        },
    )
    assert resp.status_code == 201
    alerts = resp.json()["triggeredAlerts"]
    assert len(alerts) == 1
    assert alerts[0]["alertType"] == "SENSOR_FAULT"
    assert alerts[0]["severity"] == "CRITICAL"

    with db_conn.cursor() as cur:
        cur.execute("SELECT raw_status, temperature_c FROM telemetry_records WHERE device_id = %s", (temp_device_id,))
        row = cur.fetchone()
    assert row["raw_status"] == "SENSOR_CRC_ERROR"
    assert row["temperature_c"] is None


@pytest.mark.live_db
def test_disconnect_offline_single_alert_and_reconnect_online(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    # 使用 1 秒最小心跳超时，快速可复现断线离线判定
    assert register_device(http_client, temp_device_id, heartbeat_timeout_sec=1).status_code == 201
    first = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 1,
            "sourceType": "SIMULATED",
            "temperatureC": 23.0,
            "humidityPct": 50.0,
            "rawStatus": "OK",
        },
    )
    assert first.status_code == 201
    assert http_client.get(f"/api/v1/devices/{temp_device_id}").json()["status"] == "ONLINE"

    time.sleep(1.3)
    assert http_client.get(f"/api/v1/devices/{temp_device_id}").json()["status"] == "OFFLINE"
    assert http_client.get(f"/api/v1/devices/{temp_device_id}").json()["status"] == "OFFLINE"

    with db_conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(*) AS cnt FROM alerts WHERE device_id = %s AND alert_type = 'DEVICE_OFFLINE' AND status = 'OPEN'",
            (temp_device_id,),
        )
        assert cur.fetchone()["cnt"] == 1

    # 断线重连后发送新序号，恢复 ONLINE
    rec = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 2,
            "sourceType": "SIMULATED",
            "temperatureC": 23.4,
            "humidityPct": 51.0,
            "rawStatus": "OK",
        },
    )
    assert rec.status_code == 201
    assert http_client.get(f"/api/v1/devices/{temp_device_id}").json()["status"] == "ONLINE"


@pytest.mark.live_db
def test_timeout_offline_queue_flush_idempotent(
    base_url: str, http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(http_client, temp_device_id).status_code == 201

    # 模拟断网/超时到不可达端口 -> 帧入本地队列
    sim = HttpDeviceClient("http://127.0.0.1:19999", timeout_sec=0.3)
    p1 = TelemetryPayload(temp_device_id, 1, temperature_c=25.0, humidity_pct=52.0)
    ok, outcome = sim.send_telemetry(p1, queue_on_failure=True)
    assert ok is False
    assert isinstance(outcome, str)
    assert len(sim.offline_queue) == 1

    # 模拟恢复连通并补发 + 再次重复发送验证幂等
    sim.base_url = base_url
    sim.timeout_sec = 3.0
    flushed = sim.flush_queue()
    assert flushed == [(1, True, 201)]
    assert len(sim.offline_queue) == 0

    replay_ok, replay_code = sim.send_telemetry(p1)
    assert replay_ok is True
    assert replay_code == 409

    with db_conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) AS cnt FROM telemetry_records WHERE device_id = %s", (temp_device_id,))
        assert cur.fetchone()["cnt"] == 1
