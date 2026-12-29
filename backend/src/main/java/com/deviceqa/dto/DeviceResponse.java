package com.deviceqa.dto;

import com.deviceqa.model.DeviceStatus;
import com.deviceqa.model.SourceType;
import java.math.BigDecimal;
import java.time.Instant;

public record DeviceResponse(
        String deviceId,
        String deviceName,
        String model,
        SourceType sourceType,
        String firmwareVersion,
        DeviceStatus status,
        BigDecimal tempMin,
        BigDecimal tempMax,
        BigDecimal humMin,
        BigDecimal humMax,
        int heartbeatTimeoutSec,
        Instant lastSeenAt,
        Instant createdAt,
        Instant updatedAt,
        BigDecimal latestTemperatureC,
        BigDecimal latestHumidityPct,
        String latestRawStatus,
        long openAlertCount
) {
}
