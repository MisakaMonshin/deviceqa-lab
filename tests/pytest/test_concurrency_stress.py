"""MySQL 8.4 + Spring Boot + HikariCP 高并发实库压测矩阵（CS-01～CS-03）。

设计源自莫宁 xhigh 架构蓝图：
- CS-01: 30 并发提交同一 (device_id, seq_no) -> 恰好 1 个 201 + 29 个 409 DUPLICATE_SEQ_NO，DB 恰好 1 条遥测与 1 条 TEMP_HIGH 告警；
- CS-02: 20 并发读取超时设备列表 GET /api/v1/devices -> 恰好 1 条 OPEN 状态 DEVICE_OFFLINE 告警；
- CS-03: 40 并发混合读写（10 台独立设备，20 写 / 12 读设备 / 8 读告警，共 1000 请求），采样真实 P50/P95/P99/max/error_rate。

所有测试设备使用独立 stress-* 前缀，结束时按精确 device_id 清理并复查零残留；
报告以临时文件原子写入 reports/concurrency_benchmark.json，严禁编造任何数值。
"""

from __future__ import annotations

import json
import math
import os
import threading
import time
import uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx
import pymysql
import pytest

from conftest import ROOT_DIR, register_device

REPORT_PATH = ROOT_DIR / "reports" / "concurrency_benchmark.json"


def _percentile_nearest_rank(samples: list[float], q: float) -> float | None:
    if not samples:
        return None
    ordered = sorted(samples)
    idx = math.ceil(q * len(ordered)) - 1
    idx = max(0, min(idx, len(ordered) - 1))
    return round(ordered[idx], 3)


def _latency_summary(samples: list[float]) -> dict[str, float | None]:
    if not samples:
        return {"p50": None, "p95": None, "p99": None, "max": None}
    return {
        "p50": _percentile_nearest_rank(samples, 0.50),
        "p95": _percentile_nearest_rank(samples, 0.95),
        "p99": _percentile_nearest_rank(samples, 0.99),
        "max": round(max(samples), 3),
    }


def _cleanup_devices(db_conn: pymysql.Connection, device_ids: list[str]) -> int:
    if not device_ids:
        return 0
    placeholders = ",".join(["%s"] * len(device_ids))
    with db_conn.cursor() as cur:
        cur.execute(f"DELETE FROM alerts WHERE device_id IN ({placeholders})", device_ids)
        cur.execute(f"DELETE FROM telemetry_records WHERE device_id IN ({placeholders})", device_ids)
        cur.execute(f"DELETE FROM devices WHERE device_id IN ({placeholders})", device_ids)
        leftover = 0
        for tbl in ("alerts", "telemetry_records", "devices"):
            cur.execute(f"SELECT COUNT(*) AS cnt FROM {tbl} WHERE device_id IN ({placeholders})", device_ids)
            leftover += int(cur.fetchone()["cnt"])
    return leftover


def _update_benchmark_report(scenario_entry: dict[str, Any], mysql_version: str) -> None:
    REPORT_PATH.parent.mkdir(parents=True, exist_ok=True)
    existing: dict[str, Any] = {}
    if REPORT_PATH.exists():
        try:
            existing = json.loads(REPORT_PATH.read_text(encoding="utf-8"))
        except ValueError:
            existing = {}

    scenarios_map: dict[str, dict[str, Any]] = {
        s["id"]: s for s in existing.get("scenarios", []) if isinstance(s, dict) and "id" in s
    }
    scenarios_map[scenario_entry["id"]] = scenario_entry

    payload = {
        "schema_version": "1.0",
        "generated_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "environment": {
            "source_type": "SIMULATED",
            "hardware_verified": False,
            "shared_db": True,
            "mysql_version": mysql_version,
            "hikari_max_pool_size": 10,
            "hikari_connection_timeout_ms": 3000,
        },
        "scenarios": [scenarios_map[k] for k in sorted(scenarios_map.keys())],
    }
    tmp_path = REPORT_PATH.with_suffix(f".json.{os.getpid()}.tmp")
    tmp_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(tmp_path, REPORT_PATH)


def _fetch_mysql_version(db_conn: pymysql.Connection) -> str:
    with db_conn.cursor() as cur:
        cur.execute("SELECT VERSION() AS v")
        return str(cur.fetchone()["v"])


def _new_pool_client(base_url: str) -> httpx.Client:
    limits = httpx.Limits(max_connections=64, max_keepalive_connections=64)
    return httpx.Client(base_url=base_url, trust_env=False, timeout=10.0, limits=limits)


@pytest.mark.live_db
@pytest.mark.stress
def test_cs01_duplicate_seq_30_concurrent(base_url: str, db_conn: pymysql.Connection) -> None:
    device_id = f"stress-cs01-{uuid.uuid4().hex[:8]}"
    created_ids = [device_id]
    concurrency = 30
    mysql_ver = _fetch_mysql_version(db_conn)
    status_counts: Counter[str] = Counter()
    transport_errors: Counter[str] = Counter()
    latencies: list[float] = []
    conflicts: list[dict[str, Any]] = []
    created_telemetry_id: int | None = None
    unexpected_errors = 0
    db_ok = False
    leftover = -1

    try:
        with _new_pool_client(base_url) as client:
            reg = register_device(client, device_id, temp_min=15.0, temp_max=30.0, heartbeat_timeout_sec=3600)
            assert reg.status_code == 201, reg.text

            barrier = threading.Barrier(concurrency)
            payload = {
                "deviceId": device_id,
                "seqNo": 1,
                "sourceType": "SIMULATED",
                "temperatureC": 30.01,
                "humidityPct": 50.00,
                "rawStatus": "OK",
            }

            def worker() -> tuple[int | None, float, dict[str, Any] | None, str | None]:
                barrier.wait(timeout=10.0)
                t0 = time.perf_counter_ns()
                try:
                    resp = client.post("/api/v1/telemetry", json=payload)
                    ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                    body = resp.json() if resp.headers.get("content-type", "").startswith("application/json") else {}
                    return resp.status_code, ms, body, None
                except Exception as exc:
                    ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                    return None, ms, None, type(exc).__name__

            with ThreadPoolExecutor(max_workers=concurrency) as ex:
                futs = [ex.submit(worker) for _ in range(concurrency)]
                for fut in as_completed(futs):
                    code, ms, body, err = fut.result()
                    latencies.append(ms)
                    if err is not None:
                        transport_errors[err] += 1
                        unexpected_errors += 1
                    else:
                        status_counts[str(code)] += 1
                        if code == 201 and isinstance(body, dict):
                            telemetry_obj = body.get("telemetry") or {}
                            created_telemetry_id = telemetry_obj.get("id") if isinstance(telemetry_obj, dict) else None
                        elif code == 409 and isinstance(body, dict):
                            conflicts.append(body)
                        else:
                            unexpected_errors += 1

        with db_conn.cursor() as cur:
            cur.execute("SELECT COUNT(*) AS cnt FROM telemetry_records WHERE device_id = %s", (device_id,))
            telemetry_count = int(cur.fetchone()["cnt"])
            cur.execute(
                "SELECT alert_type, severity, telemetry_id FROM alerts WHERE device_id = %s", (device_id,)
            )
            alerts = cur.fetchall()

        assert status_counts.get("201", 0) == 1, status_counts
        assert status_counts.get("409", 0) == concurrency - 1, status_counts
        assert not transport_errors, transport_errors
        assert created_telemetry_id is not None
        assert all(c.get("errorCode") == "DUPLICATE_SEQ_NO" for c in conflicts)
        assert all(
            (c.get("details") or {}).get("existingTelemetryId") == created_telemetry_id for c in conflicts
        )
        assert telemetry_count == 1
        assert len(alerts) == 1
        assert alerts[0]["alert_type"] == "TEMP_HIGH"
        assert alerts[0]["severity"] == "WARN"
        assert int(alerts[0]["telemetry_id"]) == int(created_telemetry_id)
        db_ok = True
    finally:
        leftover = _cleanup_devices(db_conn, created_ids)
        _update_benchmark_report(
            {
                "id": "CS-01",
                "name": "30-way duplicate (device_id, seq_no) contention",
                "executed": True,
                "concurrency": concurrency,
                "planned_requests": concurrency,
                "attempted": len(latencies),
                "unexpected_errors": unexpected_errors,
                "error_rate": round(unexpected_errors / len(latencies), 6) if latencies else None,
                "status_counts": dict(status_counts),
                "transport_errors": dict(transport_errors),
                "latency_ms": _latency_summary(latencies),
                "db_assertions_passed": db_ok,
                "cleanup_verified": leftover == 0,
            },
            mysql_ver,
        )
    assert leftover == 0


@pytest.mark.live_db
@pytest.mark.stress
def test_cs02_offline_alert_20_concurrent(base_url: str, db_conn: pymysql.Connection) -> None:
    device_id = f"stress-cs02-{uuid.uuid4().hex[:8]}"
    created_ids = [device_id]
    concurrency = 20
    mysql_ver = _fetch_mysql_version(db_conn)
    status_counts: Counter[str] = Counter()
    transport_errors: Counter[str] = Counter()
    latencies: list[float] = []
    unexpected_errors = 0
    db_ok = False
    leftover = -1

    try:
        with _new_pool_client(base_url) as client:
            reg = register_device(client, device_id, heartbeat_timeout_sec=5)
            assert reg.status_code == 201, reg.text
            t_resp = client.post(
                "/api/v1/telemetry",
                json={
                    "deviceId": device_id,
                    "seqNo": 1,
                    "sourceType": "SIMULATED",
                    "temperatureC": 25.00,
                    "humidityPct": 50.00,
                    "rawStatus": "OK",
                },
            )
            assert t_resp.status_code == 201, t_resp.text

            with db_conn.cursor() as cur:
                cur.execute(
                    "UPDATE devices SET last_seen_at = DATE_SUB(NOW(3), INTERVAL 60 SECOND) WHERE device_id = %s",
                    (device_id,),
                )

            barrier = threading.Barrier(concurrency)
            target_statuses: list[str] = []

            def worker() -> tuple[int | None, float, str | None, str | None]:
                barrier.wait(timeout=10.0)
                t0 = time.perf_counter_ns()
                try:
                    resp = client.get("/api/v1/devices")
                    ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                    st = None
                    if resp.status_code == 200:
                        for row in resp.json():
                            if row.get("deviceId") == device_id:
                                st = row.get("status")
                                break
                    return resp.status_code, ms, st, None
                except Exception as exc:
                    ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                    return None, ms, None, type(exc).__name__

            with ThreadPoolExecutor(max_workers=concurrency) as ex:
                futs = [ex.submit(worker) for _ in range(concurrency)]
                for fut in as_completed(futs):
                    code, ms, st, err = fut.result()
                    latencies.append(ms)
                    if err is not None:
                        transport_errors[err] += 1
                        unexpected_errors += 1
                    else:
                        status_counts[str(code)] += 1
                        if code == 200 and st is not None:
                            target_statuses.append(st)
                        else:
                            unexpected_errors += 1

            # 串行再查 3 次确认不继续新增重复告警
            for _ in range(3):
                assert client.get("/api/v1/devices").status_code == 200

        with db_conn.cursor() as cur:
            cur.execute(
                "SELECT status, telemetry_id FROM alerts WHERE device_id = %s AND alert_type = 'DEVICE_OFFLINE'",
                (device_id,),
            )
            offline_alerts = cur.fetchall()

        assert status_counts.get("200", 0) == concurrency, status_counts
        assert len(target_statuses) == concurrency
        assert all(s == "OFFLINE" for s in target_statuses)
        assert len(offline_alerts) == 1, offline_alerts
        assert offline_alerts[0]["status"] == "OPEN"
        assert offline_alerts[0]["telemetry_id"] is None
        db_ok = True
    finally:
        leftover = _cleanup_devices(db_conn, created_ids)
        _update_benchmark_report(
            {
                "id": "CS-02",
                "name": "20-way concurrent GET /api/v1/devices offline alert idempotency",
                "executed": True,
                "concurrency": concurrency,
                "planned_requests": concurrency,
                "attempted": len(latencies),
                "unexpected_errors": unexpected_errors,
                "error_rate": round(unexpected_errors / len(latencies), 6) if latencies else None,
                "status_counts": dict(status_counts),
                "transport_errors": dict(transport_errors),
                "latency_ms": _latency_summary(latencies),
                "db_assertions_passed": db_ok,
                "cleanup_verified": leftover == 0,
            },
            mysql_ver,
        )
    assert leftover == 0


@pytest.mark.live_db
@pytest.mark.stress
def test_cs03_mixed_read_write_40_concurrent(base_url: str, db_conn: pymysql.Connection) -> None:
    prefix = f"stress-cs03-{uuid.uuid4().hex[:6]}"
    device_ids = [f"{prefix}-{i:02d}" for i in range(10)]
    ops_per_thread = 25  # 40 * 25 = 1000 requests
    total_planned = 40 * ops_per_thread
    mysql_ver = _fetch_mysql_version(db_conn)
    status_counts: Counter[str] = Counter()
    transport_errors: Counter[str] = Counter()
    all_latencies: list[float] = []
    by_endpoint: dict[str, list[float]] = {
        "POST /api/v1/telemetry": [],
        "GET /api/v1/devices": [],
        "GET /api/v1/alerts": [],
    }
    unexpected_errors = 0
    db_ok = False
    leftover = -1

    try:
        with _new_pool_client(base_url) as client:
            for did in device_ids:
                reg = register_device(client, did, temp_min=15.0, temp_max=32.0, heartbeat_timeout_sec=3600)
                assert reg.status_code == 201, reg.text

            # 预热请求（不纳入正式统计）
            assert client.get("/api/v1/devices").status_code == 200
            assert client.get("/api/v1/alerts", params={"deviceId": device_ids[0]}).status_code == 200

            barrier = threading.Barrier(40)

            def write_worker(dev_idx: int, parity: int) -> list[tuple[str, int | None, float, str | None]]:
                out = []
                did = device_ids[dev_idx]
                barrier.wait(timeout=15.0)
                for k in range(ops_per_thread):
                    seq_no = 1 + k * 2 + parity  # 奇/偶互不冲突，1..50
                    payload = {
                        "deviceId": did,
                        "seqNo": seq_no,
                        "sourceType": "SIMULATED",
                        "temperatureC": 25.00,
                        "humidityPct": 50.00,
                        "rawStatus": "OK",
                    }
                    t0 = time.perf_counter_ns()
                    try:
                        r = client.post("/api/v1/telemetry", json=payload)
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("POST /api/v1/telemetry", r.status_code, ms, None))
                    except Exception as exc:
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("POST /api/v1/telemetry", None, ms, type(exc).__name__))
                return out

            def read_devices_worker() -> list[tuple[str, int | None, float, str | None]]:
                out = []
                barrier.wait(timeout=15.0)
                for _ in range(ops_per_thread):
                    t0 = time.perf_counter_ns()
                    try:
                        r = client.get("/api/v1/devices")
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("GET /api/v1/devices", r.status_code, ms, None))
                    except Exception as exc:
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("GET /api/v1/devices", None, ms, type(exc).__name__))
                return out

            def read_alerts_worker(dev_idx: int) -> list[tuple[str, int | None, float, str | None]]:
                out = []
                did = device_ids[dev_idx]
                barrier.wait(timeout=15.0)
                for _ in range(ops_per_thread):
                    t0 = time.perf_counter_ns()
                    try:
                        r = client.get("/api/v1/alerts", params={"deviceId": did})
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("GET /api/v1/alerts", r.status_code, ms, None))
                    except Exception as exc:
                        ms = (time.perf_counter_ns() - t0) / 1_000_000.0
                        out.append(("GET /api/v1/alerts", None, ms, type(exc).__name__))
                return out

            with ThreadPoolExecutor(max_workers=40) as ex:
                futs = []
                for i in range(10):
                    futs.append(ex.submit(write_worker, i, 0))
                    futs.append(ex.submit(write_worker, i, 1))
                for _ in range(12):
                    futs.append(ex.submit(read_devices_worker))
                for i in range(8):
                    futs.append(ex.submit(read_alerts_worker, i))

                for fut in as_completed(futs):
                    for ep, code, ms, err in fut.result():
                        all_latencies.append(ms)
                        by_endpoint[ep].append(ms)
                        if err is not None:
                            transport_errors[err] += 1
                            unexpected_errors += 1
                        else:
                            status_counts[str(code)] += 1
                            expected = 201 if ep.startswith("POST") else 200
                            if code != expected:
                                unexpected_errors += 1

        placeholders = ",".join(["%s"] * len(device_ids))
        with db_conn.cursor() as cur:
            cur.execute(
                f"SELECT COUNT(*) AS cnt FROM telemetry_records WHERE device_id IN ({placeholders})", device_ids
            )
            total_tel = int(cur.fetchone()["cnt"])
            cur.execute(
                f"SELECT device_id, COUNT(DISTINCT seq_no) AS distinct_seq "
                f"FROM telemetry_records WHERE device_id IN ({placeholders}) GROUP BY device_id",
                device_ids,
            )
            per_dev = cur.fetchall()
            cur.execute(
                f"SELECT COUNT(*) AS cnt FROM alerts WHERE device_id IN ({placeholders})", device_ids
            )
            total_alerts = int(cur.fetchone()["cnt"])

        assert unexpected_errors == 0, f"status={status_counts} errs={transport_errors}"
        assert status_counts.get("201", 0) == 20 * ops_per_thread
        assert status_counts.get("200", 0) == 20 * ops_per_thread
        assert total_tel == 20 * ops_per_thread
        assert len(per_dev) == 10 and all(int(r["distinct_seq"]) == 2 * ops_per_thread for r in per_dev)
        assert total_alerts == 0
        db_ok = True
    finally:
        leftover = _cleanup_devices(db_conn, device_ids)
        _update_benchmark_report(
            {
                "id": "CS-03",
                "name": "40-way mixed read/write benchmark (1000 requests across 10 devices)",
                "executed": True,
                "concurrency": 40,
                "planned_requests": total_planned,
                "attempted": len(all_latencies),
                "unexpected_errors": unexpected_errors,
                "error_rate": round(unexpected_errors / len(all_latencies), 6) if all_latencies else None,
                "status_counts": dict(status_counts),
                "transport_errors": dict(transport_errors),
                "latency_ms": _latency_summary(all_latencies),
                "by_endpoint": {ep: _latency_summary(vals) for ep, vals in by_endpoint.items()},
                "db_assertions_passed": db_ok,
                "cleanup_verified": leftover == 0,
            },
            mysql_ver,
        )
    assert leftover == 0
