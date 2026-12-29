"""无效参数、来源隔离与重复上报幂等实库测试。"""

from __future__ import annotations

import httpx
import pymysql
import pytest

from conftest import register_device


@pytest.mark.live_db
@pytest.mark.parametrize(
    "payload",
    [
        {"deviceId": "", "seqNo": 1, "sourceType": "SIMULATED", "temperatureC": 25.0, "humidityPct": 50.0},
        {"deviceId": "x", "seqNo": 0, "sourceType": "SIMULATED", "temperatureC": 25.0, "humidityPct": 50.0},
        {"deviceId": "x", "seqNo": 1, "sourceType": "FAKE_SRC", "temperatureC": 25.0, "humidityPct": 50.0},
    ],
)
def test_invalid_schema_rejected_400(http_client: httpx.Client, payload: dict) -> None:
    resp = http_client.post("/api/v1/telemetry", json=payload)
    assert resp.status_code == 400


@pytest.mark.live_db
def test_unregistered_device_rejected_404(http_client: httpx.Client) -> None:
    resp = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": "nonexistent-qa-device",
            "seqNo": 1,
            "sourceType": "SIMULATED",
            "temperatureC": 25.0,
            "humidityPct": 50.0,
            "rawStatus": "OK",
        },
    )
    assert resp.status_code == 404
    assert resp.json()["errorCode"] == "DEVICE_NOT_FOUND"


@pytest.mark.live_db
def test_source_type_mismatch_and_out_of_range_rejected_400(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(http_client, temp_device_id, source_type="SIMULATED").status_code == 201

    mismatch = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 1,
            "sourceType": "HARDWARE_ESP32S3",
            "temperatureC": 25.0,
            "humidityPct": 50.0,
            "rawStatus": "OK",
        },
    )
    assert mismatch.status_code == 400
    assert mismatch.json()["errorCode"] == "SOURCE_TYPE_MISMATCH"

    oob = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 2,
            "sourceType": "SIMULATED",
            "temperatureC": -40.01,
            "humidityPct": 50.0,
            "rawStatus": "OK",
        },
    )
    assert oob.status_code == 400
    assert oob.json()["errorCode"] == "OUT_OF_PHYSICAL_RANGE"

    missing = http_client.post(
        "/api/v1/telemetry",
        json={
            "deviceId": temp_device_id,
            "seqNo": 3,
            "sourceType": "SIMULATED",
            "temperatureC": None,
            "humidityPct": 50.0,
            "rawStatus": "OK",
        },
    )
    assert missing.status_code == 400
    assert missing.json()["errorCode"] == "MISSING_MEASUREMENT"

    with db_conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) AS cnt FROM telemetry_records WHERE device_id = %s", (temp_device_id,))
        assert cur.fetchone()["cnt"] == 0


@pytest.mark.live_db
def test_duplicate_seq_no_returns_409_without_duplicate_rows_or_alerts(
    http_client: httpx.Client, db_conn: pymysql.Connection, temp_device_id: str
) -> None:
    assert register_device(http_client, temp_device_id, temp_max=30.0).status_code == 201
    payload = {
        "deviceId": temp_device_id,
        "seqNo": 77,
        "sourceType": "SIMULATED",
        "temperatureC": 36.0,
        "humidityPct": 50.0,
        "rawStatus": "OK",
    }
    first = http_client.post("/api/v1/telemetry", json=payload)
    assert first.status_code == 201
    first_id = first.json()["telemetry"]["id"]

    dup = http_client.post("/api/v1/telemetry", json=payload)
    assert dup.status_code == 409
    assert dup.json()["errorCode"] == "DUPLICATE_SEQ_NO"
    assert dup.json()["details"]["existingTelemetryId"] == first_id

    with db_conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) AS cnt FROM telemetry_records WHERE device_id = %s", (temp_device_id,))
        assert cur.fetchone()["cnt"] == 1
        cur.execute("SELECT COUNT(*) AS cnt FROM alerts WHERE device_id = %s", (temp_device_id,))
        assert cur.fetchone()["cnt"] == 1


@pytest.mark.live_db
def test_threshold_change_and_rejection(http_client, temp_device_id, db_conn):
    assert register_device(http_client, temp_device_id).status_code == 201
    path = f"/api/v1/devices/{temp_device_id}/thresholds"
    valid = dict(tempMin=-5, tempMax=28, humMin=0, humMax=90, heartbeatTimeoutSec=10)
    response = http_client.put(path, json=valid)
    assert response.status_code == 200
    assert all(response.json()[key] == value for key, value in valid.items())
    for change in (dict(tempMin=28), dict(humMax=-1), dict(tempMax=28.001), dict(heartbeatTimeoutSec=0)):
        assert http_client.put(path, json=valid | change).status_code == 400
    with db_conn.cursor() as cur:
        cur.execute("SELECT temp_max, hum_max FROM devices WHERE device_id=%s", (temp_device_id,))
        assert cur.fetchone() == {"temp_max": 28, "hum_max": 90}


@pytest.mark.live_db
@pytest.mark.parametrize("limit", ["", "0", "-1", "501", "abc"])
def test_invalid_alert_limit(http_client, limit):
    response = http_client.get("/api/v1/alerts", params={"limit": limit})
    assert response.status_code == 400
    assert response.json()["errorCode"] == ("INVALID_REQUEST" if limit == "abc" else "INVALID_LIMIT")
