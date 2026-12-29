package com.deviceqa.model;

import java.math.BigDecimal;
import java.time.Instant;

public record Device(
        String deviceId,
        String deviceName,
        String model,
        SourceType sourceType,
        String firmwareVersion,
        BigDecimal tempMin,
        BigDecimal tempMax,
        BigDecimal humMin,
        BigDecimal humMax,
        int heartbeatTimeoutSec,
        Instant lastSeenAt,
        Instant createdAt,
        Instant updatedAt
) {
}
