"""正常流程、等价类与边界值实库集成测试（SIMULATED）。"""

from __future__ import annotations

import httpx
import pymysql
import pytest

from conftest import register_device


@pytest.mark.live_db
def test_health_reports_mysql_up(http_client: httpx.Client) -> None:
    resp = http_client.get("/api/v1/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "UP"
    assert body["database"] == "UP"
    assert "MySQL" in body["dbProduct"]


@pytest.mark.live_db
def test_normal_register_ingest_history_and_db_consistency(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    reg = register_device(http_client, temp_device_id)
    assert reg.status_code == 201
    assert reg.json()["status"] == "NEVER_SEEN"
    assert reg.json()["sourceType"] == "SIMULATED"

    post = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 1,
            "sourceType": "SIMULATED",
            "temperatureC": 24.65,
            "humidityPct": 53.20,
            "batteryMv": 3300,
            "rssiDbm": -54,
            "rawStatus": "OK",
        },
    )
    assert post.status_code == 201
    data = post.json()
    assert data["triggeredAlerts"] == []
    assert data["deviceStatus"] == "ONLINE"

    # 直连 MySQL 8.4 核对持久化结果
    with db_conn.cursor() as cur:
        cur.execute(
            "SELECT source_type, temperature_c, humidity_pct, raw_status FROM telemetry_records WHERE device_id = %s",
            (temp_device_id,),
        )
        rows = cur.fetchall()
    assert len(rows) == 1
    assert rows[0]["source_type"] == "SIMULATED"
    assert float(rows[0]["temperature_c"]) == pytest.approx(24.65, abs=1e-2)
    assert float(rows[0]["humidity_pct"]) == pytest.approx(53.20, abs=1e-2)
    assert rows[0]["raw_status"] == "OK"

    hist = http_client.get(f"/api/v1/devices/{temp_device_id}/telemetry?limit=10")
    assert hist.status_code == 200
    assert len(hist.json()) == 1


@pytest.mark.live_db
def test_aht20_physical_range_endpoints_accepted(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(http_client, temp_device_id, temp_min=10.0, temp_max=30.0).status_code == 201

    cases = [
        (1, -40.0, 0.0),   # 物理下限
        (2, 85.0, 100.0),  # 物理上限
    ]
    for seq, temp, hum in cases:
        resp = http_client.post(
            "/api/v1/telemetry",
            json={
                "deviceId": temp_device_id,
                "seqNo": seq,
                "sourceType": "SIMULATED",
                "temperatureC": temp,
                "humidityPct": hum,
                "rawStatus": "OK",
            },
        )
        assert resp.status_code == 201

    with db_conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) AS cnt FROM alerts WHERE device_id = %s", (temp_device_id,))
        assert cur.fetchone()["cnt"] == 4


@pytest.mark.live_db
def test_threshold_open_interval_and_ack_consistency(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(
        http_client, temp_device_id, temp_min=15.0, temp_max=30.0, hum_min=25.0, hum_max=80.0
    ).status_code == 201

    # 边界本身不告警
    exact = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 1,
            "sourceType": "SIMULATED",
            "temperatureC": 30.00,
            "humidityPct": 80.00,
            "rawStatus": "OK",
        },
    )
    assert exact.status_code == 201
    assert exact.json()["triggeredAlerts"] == []

    # 超过阈值 +0.01 -> WARN；再超 +5.00 -> CRITICAL
    warn_resp = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 2,
            "sourceType": "SIMULATED",
            "temperatureC": 30.01,
            "humidityPct": 24.99,
            "rawStatus": "OK",
        },
    )
    assert warn_resp.status_code == 201
    alerts = warn_resp.json()["triggeredAlerts"]
    assert {a["alertType"] for a in alerts} == {"TEMP_HIGH", "HUM_LOW"}
    assert all(a["severity"] == "WARN" for a in alerts)

    crit_resp = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 3,
            "sourceType": "SIMULATED",
            "temperatureC": 35.00,
            "humidityPct": 50.00,
            "rawStatus": "OK",
        },
    )
    assert crit_resp.status_code == 201
    crit_alert = crit_resp.json()["triggeredAlerts"][0]
    assert crit_alert["severity"] == "CRITICAL"

    ack = http_client.post(f"/api/v1/alerts/{crit_alert['id']}/ack")
    assert ack.status_code == 200
    assert ack.json()["status"] == "ACKED"

    with db_conn.cursor() as cur:
        cur.execute("SELECT status, acked_at FROM alerts WHERE id = %s", (crit_alert["id"],))
        row = cur.fetchone()
    assert row["status"] == "ACKED"
    assert row["acked_at"] is not None
