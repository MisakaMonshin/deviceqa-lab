"""设备端统一通信契约与 HTTP 上报客户端。

设计原则：
1. 与未来 ESP32-S3 + AHT20 固件使用完全一致的 JSON 字段；
2. 强制要求显式 source_type（模拟设备为 SIMULATED，真机为 HARDWARE_ESP32S3）；
3. 支持离线缓冲队列：发送失败时按原 seq_no 暂存，恢复连通后补发，配合后端幂等约束验证不丢不重；
4. 本地回环请求使用 trust_env=False，避免系统代理拦截 127.0.0.1。
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

import httpx


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


@dataclass(frozen=True)
class TelemetryPayload:
    device_id: str
    seq_no: int
    source_type: str = "SIMULATED"
    temperature_c: float | None = 24.5
    humidity_pct: float | None = 52.0
    battery_mv: int | None = 3300
    rssi_dbm: int | None = -56
    raw_status: str = "OK"
    sampled_at: str = field(default_factory=utc_now_iso)

    def to_json(self) -> dict[str, Any]:
        return {
            "deviceId": self.device_id,
            "seqNo": self.seq_no,
            "sourceType": self.source_type,
            "temperatureC": self.temperature_c,
            "humidityPct": self.humidity_pct,
            "batteryMv": self.battery_mv,
            "rssiDbm": self.rssi_dbm,
            "rawStatus": self.raw_status,
            "sampledAt": self.sampled_at,
        }


class HttpDeviceClient:
    """可替换的设备端 HTTP 客户端（ESP32-S3 固件只需复现同款 POST JSON 与 retry 语义）。"""

    def __init__(self, base_url: str, timeout_sec: float = 3.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout_sec = timeout_sec
        self.offline_queue: deque[TelemetryPayload] = deque()

    def register_device(
        self,
        device_id: str,
        device_name: str,
        source_type: str = "SIMULATED",
        temp_min: float = 15.0,
        temp_max: float = 32.0,
        hum_min: float = 25.0,
        hum_max: float = 80.0,
        heartbeat_timeout_sec: int = 15,
    ) -> httpx.Response:
        if source_type != "SIMULATED":
            raise ValueError("模拟器仅允许 SIMULATED")
        with httpx.Client(trust_env=False, timeout=self.timeout_sec) as client:
            return client.post(
                f"{self.base_url}/api/v1/devices",
                json={
                    "deviceId": device_id,
                    "deviceName": device_name,
                    "model": "ESP32-S3 + AHT20 (SIMULATED)" if source_type == "SIMULATED" else "ESP32-S3 + AHT20",
                    "sourceType": source_type,
                    "firmwareVersion": "sim-0.1.0" if source_type == "SIMULATED" else "esp32s3-0.1.0",
                    "tempMin": temp_min,
                    "tempMax": temp_max,
                    "humMin": hum_min,
                    "humMax": hum_max,
                    "heartbeatTimeoutSec": heartbeat_timeout_sec,
                },
            )

    def send_telemetry(self, payload: TelemetryPayload, *, queue_on_failure: bool = True) -> tuple[bool, int | str]:
        if payload.source_type != "SIMULATED":
            raise ValueError("模拟器仅允许 SIMULATED")
        try:
            with httpx.Client(trust_env=False, timeout=self.timeout_sec) as client:
                resp = client.post(f"{self.base_url}/api/v1/telemetry", json=payload.to_json())
            if resp.status_code in (200, 201, 409):
                # 409 表示相同 seq_no 已入库，设备端视为幂等成功，无需反复重传
                return True, resp.status_code
            if queue_on_failure and resp.status_code >= 500:
                self.offline_queue.append(payload)
            return False, resp.status_code
        except httpx.RequestError as exc:
            if queue_on_failure:
                self.offline_queue.append(payload)
            return False, type(exc).__name__

    def flush_queue(self) -> list[tuple[int, bool, int | str]]:
        """断线恢复后按 FIFO 补发本地缓存帧。"""
        results: list[tuple[int, bool, int | str]] = []
        while self.offline_queue:
            item = self.offline_queue[0]
            ok, outcome = self.send_telemetry(item, queue_on_failure=False)
            results.append((item.seq_no, ok, outcome))
            if not ok:
                break
            self.offline_queue.popleft()
        return results
