package com.deviceqa.model;

import java.math.BigDecimal;
import java.time.Instant;

public record AlertRecord(
        Long id,
        String deviceId,
        Long telemetryId,
        SourceType sourceType,
        AlertType alertType,
        AlertSeverity severity,
        BigDecimal measuredValue,
        BigDecimal thresholdValue,
        String message,
        AlertStatus status,
        Instant createdAt,
        Instant ackedAt
) {
}
