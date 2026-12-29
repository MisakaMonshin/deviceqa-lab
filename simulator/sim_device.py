"""Python 模拟设备 CLI（显式 sourceType=SIMULATED，严禁混标为真机实测）。"""

from __future__ import annotations

import argparse
import random
import time

from simulator.protocol import HttpDeviceClient, TelemetryPayload


def ensure_device(client: HttpDeviceClient, device_id: str, timeout_sec: int = 15) -> None:
    resp = client.register_device(
        device_id=device_id,
        device_name=f"模拟温湿度节点 {device_id}",
        source_type="SIMULATED",
        heartbeat_timeout_sec=timeout_sec,
    )
    if resp.status_code not in (201, 409):
        raise RuntimeError(f"注册模拟设备失败: HTTP {resp.status_code} {resp.text}")


def run_scenario(args: argparse.Namespace) -> None:
    client = HttpDeviceClient(args.base_url, timeout_sec=args.timeout)
    ensure_device(client, args.device_id, timeout_sec=args.heartbeat_timeout)
    seq = args.start_seq

    if args.scenario == "normal":
        for i in range(args.count):
            temp = round(23.5 + random.uniform(-1.5, 2.5), 2)
            hum = round(50.0 + random.uniform(-5.0, 6.0), 2)
            ok, code = client.send_telemetry(TelemetryPayload(args.device_id, seq, temperature_c=temp, humidity_pct=hum))
            print(f"[SIMULATED][normal] seq={seq} temp={temp} hum={hum} ok={ok} code={code}")
            seq += 1
            if i + 1 < args.count and args.interval > 0:
                time.sleep(args.interval)

    elif args.scenario == "threshold_breach":
        samples = [(30.00, 75.00), (32.50, 76.00), (38.00, 82.00), (14.50, 22.00)]
        for temp, hum in samples:
            ok, code = client.send_telemetry(TelemetryPayload(args.device_id, seq, temperature_c=temp, humidity_pct=hum))
            print(f"[SIMULATED][threshold_breach] seq={seq} temp={temp} hum={hum} ok={ok} code={code}")
            seq += 1

    elif args.scenario == "duplicate":
        payload = TelemetryPayload(args.device_id, seq, temperature_c=33.50, humidity_pct=60.00)
        for attempt in (1, 2):
            ok, code = client.send_telemetry(payload)
            print(f"[SIMULATED][duplicate] attempt={attempt} seq={seq} ok={ok} code={code}")

    elif args.scenario == "sensor_fault":
        payload = TelemetryPayload(
            args.device_id, seq, temperature_c=None, humidity_pct=None, raw_status="SENSOR_CRC_ERROR"
        )
        ok, code = client.send_telemetry(payload)
        print(f"[SIMULATED][sensor_fault] seq={seq} raw_status=SENSOR_CRC_ERROR ok={ok} code={code}")

    elif args.scenario == "disconnect_reconnect":
        ok, code = client.send_telemetry(TelemetryPayload(args.device_id, seq, temperature_c=24.0, humidity_pct=50.0))
        print(f"[SIMULATED][disconnect] before silence seq={seq} ok={ok} code={code}")
        wait_s = args.heartbeat_timeout + 2
        print(f"[SIMULATED][disconnect] sleeping {wait_s}s to simulate heartbeat loss...")
        time.sleep(wait_s)
        seq += 1
        ok, code = client.send_telemetry(TelemetryPayload(args.device_id, seq, temperature_c=24.8, humidity_pct=51.2))
        print(f"[SIMULATED][reconnect] after silence seq={seq} ok={ok} code={code}")

    elif args.scenario == "timeout_retry":
        bad_client = HttpDeviceClient("http://127.0.0.1:19999", timeout_sec=0.3)
        p = TelemetryPayload(args.device_id, seq, temperature_c=25.2, humidity_pct=53.1)
        ok, outcome = bad_client.send_telemetry(p, queue_on_failure=True)
        print(f"[SIMULATED][timeout] expected failure ok={ok} outcome={outcome} queued={len(bad_client.offline_queue)}")
        bad_client.base_url = args.base_url.rstrip("/")
        bad_client.timeout_sec = args.timeout
        flushed = bad_client.flush_queue()
        print(f"[SIMULATED][retry] flushed={flushed} remaining={len(bad_client.offline_queue)}")


def main() -> None:
    parser = argparse.ArgumentParser(description="DeviceQA-Lab Python 模拟设备（SIMULATED）")
    parser.add_argument("--base-url", default="http://127.0.0.1:18088")
    parser.add_argument("--device-id", default="sim-esp32s3-01")
    parser.add_argument(
        "--scenario",
        choices=["normal", "threshold_breach", "duplicate", "sensor_fault", "disconnect_reconnect", "timeout_retry"],
        default="normal",
    )
    parser.add_argument("--count", type=int, default=8)
    parser.add_argument("--start-seq", type=int, default=1)
    parser.add_argument("--interval", type=float, default=0.05)
    parser.add_argument("--timeout", type=float, default=3.0)
    parser.add_argument("--heartbeat-timeout", type=int, default=15)
    args = parser.parse_args()
    run_scenario(args)


if __name__ == "__main__":
    main()
