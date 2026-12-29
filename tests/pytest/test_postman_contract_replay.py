"""Postman v2.1 集合静态校验与实库 01-09 顺序回放测试。

- 离线测试校验 JSON schema、请求数量、顺序及关键占位符；
- 实库测试（@pytest.mark.live_db）使用独立 qa-test-postman-* 设备回放全部 9 条请求，
  并在 finally 中按外键顺序（alerts -> telemetry_records -> devices）彻底清理。
"""

from __future__ import annotations

import json
import re
import time
import uuid
from pathlib import Path
from typing import Any

import httpx
import pymysql
import pytest

ROOT_DIR = Path(__file__).resolve().parents[2]
POSTMAN_DIR = ROOT_DIR / "tests" / "postman"
COLLECTION_PATH = POSTMAN_DIR / "DeviceQA-Lab.postman_collection.json"
ENVIRONMENT_PATH = POSTMAN_DIR / "DeviceQA-Lab.local.postman_environment.json"

_PLACEHOLDER_RE = re.compile(r"\{\{([A-Za-z0-9_]+)\}\}")


def _load_json(path: Path) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8-sig"))


def _render(text: str, variables: dict[str, str]) -> str:
    def _replace(match: re.Match[str]) -> str:
        key = match.group(1)
        assert key in variables, f"未定义的 Postman 变量占位符: {key}"
        return variables[key]

    return _PLACEHOLDER_RE.sub(_replace, text)


def _send_collection_item(
    client: httpx.Client,
    item: dict[str, Any],
    variables: dict[str, str],
) -> httpx.Response:
    req = item["request"]
    method = req["method"].upper()
    raw_url = req["url"]
    if isinstance(raw_url, dict):
        raw_url = raw_url["raw"]
    url = _render(raw_url, variables)
    if url.startswith(str(client.base_url)):
        url = url[len(str(client.base_url)) :] or "/"

    kwargs: dict[str, Any] = {}
    body = req.get("body")
    if body and body.get("mode") == "raw":
        rendered_body = _render(body["raw"], variables)
        kwargs["json"] = json.loads(rendered_body)

    return client.request(method, url, **kwargs)


def test_postman_collection_and_env_static_schema() -> None:
    col = _load_json(COLLECTION_PATH)
    env = _load_json(ENVIRONMENT_PATH)

    assert col["info"]["schema"].endswith("/v2.1.0/collection.json")
    items = col["item"]
    assert len(items) == 9, f"预期 9 条 Postman 请求，实际 {len(items)}"
    expected_prefixes = [f"{idx:02d} -" for idx in range(1, 10)]
    for item, prefix in zip(items, expected_prefixes, strict=True):
        assert item["name"].startswith(prefix), f"请求顺序异常: {item['name']}"

    assert env["_postman_variable_scope"] == "environment"
    enabled_keys = {entry["key"] for entry in env["values"] if entry.get("enabled", True)}
    assert {"baseUrl", "deviceId"} <= enabled_keys

    # 验证除动态运行期变量外，所有 URL/Body 占位符均有来源
    allowed_dynamic = {"seqNormal", "seqOver", "lastAlertId"}
    for item in items:
        req = item["request"]
        raw_url = req["url"] if isinstance(req["url"], str) else req["url"]["raw"]
        for key in _PLACEHOLDER_RE.findall(raw_url):
            assert key in enabled_keys or key in allowed_dynamic, f"URL 含未知变量: {key}"
        body = req.get("body")
        if body and body.get("mode") == "raw":
            for key in _PLACEHOLDER_RE.findall(body["raw"]):
                assert key in enabled_keys or key in allowed_dynamic, f"Body 含未知变量: {key}"


@pytest.mark.live_db
def test_postman_collection_live_replay_01_to_09(
    http_client: httpx.Client,
    db_conn: pymysql.Connection,
) -> None:
    col = _load_json(COLLECTION_PATH)
    items = col["item"]
    device_id = f"qa-test-postman-{uuid.uuid4().hex[:8]}"
    seq_base = int(time.time() * 1000) % 1_000_000_000 + 10_000
    variables: dict[str, str] = {
        "baseUrl": str(http_client.base_url).rstrip("/"),
        "deviceId": device_id,
        "seqNormal": str(seq_base),
        "seqOver": str(seq_base + 1),
        "lastAlertId": "",
    }

    try:
        # 01 - Health Check (DB Probe)
        r01 = _send_collection_item(http_client, items[0], variables)
        assert r01.status_code == 200
        j01 = r01.json()
        assert j01["status"] == "UP"
        assert j01["database"] == "UP"

        # 02 - Register Simulated Device (201)
        r02 = _send_collection_item(http_client, items[1], variables)
        assert r02.status_code == 201
        assert r02.json()["sourceType"] == "SIMULATED"

        # 03 - Normal Telemetry (Boundary Exact tempMax=30.00)
        r03 = _send_collection_item(http_client, items[2], variables)
        assert r03.status_code == 201
        j03 = r03.json()
        assert len(j03["triggeredAlerts"]) == 0
        assert j03["deviceStatus"] == "ONLINE"

        # 04 - Duplicate Telemetry (Expect 409)
        r04 = _send_collection_item(http_client, items[3], variables)
        assert r04.status_code == 409
        assert r04.json()["errorCode"] == "DUPLICATE_SEQ_NO"

        # 05 - Over Threshold (30.01 -> WARN Alert)
        r05 = _send_collection_item(http_client, items[4], variables)
        assert r05.status_code == 201
        j05 = r05.json()
        assert len(j05["triggeredAlerts"]) == 1
        alert = j05["triggeredAlerts"][0]
        assert alert["alertType"] == "TEMP_HIGH"
        assert alert["severity"] == "WARN"
        assert alert["sourceType"] == "SIMULATED"
        variables["lastAlertId"] = str(alert["id"])

        # 06 - Invalid Out-of-Range Temp (85.01 -> 400)
        r06 = _send_collection_item(http_client, items[5], variables)
        assert r06.status_code == 400
        assert r06.json()["errorCode"] == "OUT_OF_PHYSICAL_RANGE"

        # 07 - Source Type Mismatch (Expect 400)
        r07 = _send_collection_item(http_client, items[6], variables)
        assert r07.status_code == 400
        assert r07.json()["errorCode"] == "SOURCE_TYPE_MISMATCH"

        # 08 - Ack Alert
        r08 = _send_collection_item(http_client, items[7], variables)
        assert r08.status_code == 200
        assert r08.json()["status"] == "ACKED"

        # 09 - Query History Telemetry
        r09 = _send_collection_item(http_client, items[8], variables)
        assert r09.status_code == 200
        j09 = r09.json()
        assert isinstance(j09, list)
        assert len(j09) == 2
        assert {row["seqNo"] for row in j09} == {seq_base, seq_base + 1}
    finally:
        with db_conn.cursor() as cur:
            cur.execute("DELETE FROM alerts WHERE device_id = %s", (device_id,))
            cur.execute("DELETE FROM telemetry_records WHERE device_id = %s", (device_id,))
            cur.execute("DELETE FROM devices WHERE device_id = %s", (device_id,))
