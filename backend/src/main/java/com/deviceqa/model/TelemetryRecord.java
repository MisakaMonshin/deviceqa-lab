package com.deviceqa.model;

import java.math.BigDecimal;
import java.time.Instant;

public record TelemetryRecord(
        Long id,
        String deviceId,
        long seqNo,
        SourceType sourceType,
        BigDecimal temperatureC,
        BigDecimal humidityPct,
        Integer batteryMv,
        Integer rssiDbm,
        String rawStatus,
        Instant sampledAt,
        Instant receivedAt
) {
}
