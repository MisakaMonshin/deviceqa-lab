package com.deviceqa.dto;

import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.TelemetryRecord;
import java.util.List;

public record TelemetryIngestResponse(
        TelemetryRecord telemetry,
        List<AlertRecord> triggeredAlerts,
        String deviceStatus
) {
}
