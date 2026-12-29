import json

import httpx
import pytest

from simulator.protocol import HttpDeviceClient, TelemetryPayload


@pytest.fixture
def mock_device(monkeypatch):
    outcomes = []
    seen = []

    def handle(request):
        seen.append(json.loads(request.content))
        status = outcomes.pop(0)
        if status == "timeout":
            raise httpx.ReadTimeout("timeout", request=request)
        return httpx.Response(status)

    client = httpx.Client
    monkeypatch.setattr(httpx, "Client", lambda **kw: client(transport=httpx.MockTransport(handle), **kw))
    return HttpDeviceClient("http://mock"), outcomes, seen


def test_timeout_queues_and_409_converges(mock_device):
    device, outcomes, seen = mock_device
    outcomes.extend(["timeout", 409])
    frame = TelemetryPayload("sim", 1)
    assert device.send_telemetry(frame) == (False, "ReadTimeout")
    assert list(device.offline_queue) == [frame]
    assert device.flush_queue() == [(1, True, 409)]
    assert seen == [frame.to_json()] * 2
    assert not device.offline_queue


def test_fifo_stops_on_5xx_and_preserves_tail(mock_device):
    device, outcomes, seen = mock_device
    outcomes.extend([500, 503, 502, 201, 201])
    frames = [TelemetryPayload("sim", i) for i in (7, 8)]
    for frame in frames:
        assert not device.send_telemetry(frame)[0]
    assert device.flush_queue() == [(7, False, 502)]
    assert list(device.offline_queue) == frames
    assert device.flush_queue() == [(7, True, 201), (8, True, 201)]
    assert [p["seqNo"] for p in seen] == [7, 8, 7, 7, 8]
    assert not device.offline_queue


def test_simulator_rejects_hardware_label(mock_device):
    device, _, seen = mock_device
    with pytest.raises(ValueError):
        device.register_device("sim", "sim", "HARDWARE_ESP32S3")
    with pytest.raises(ValueError):
        device.send_telemetry(TelemetryPayload("sim", 1, "HARDWARE_ESP32S3"))
    assert not seen
