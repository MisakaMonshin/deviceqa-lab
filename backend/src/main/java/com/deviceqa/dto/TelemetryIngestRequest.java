package com.deviceqa.dto;

import com.deviceqa.model.SourceType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;

public record TelemetryIngestRequest(
        @NotBlank(message = "deviceId 不能为空")
        @Pattern(regexp = "[a-zA-Z0-9._-]{1,64}")
        String deviceId,

        @NotNull(message = "seqNo 不能为空")
        @Min(value = 1, message = "seqNo 必须 >= 1")
        Long seqNo,

        @NotNull(message = "sourceType 不能为空")
        SourceType sourceType,

        BigDecimal temperatureC,
        BigDecimal humidityPct,
        Integer batteryMv,
        Integer rssiDbm,

        @Pattern(
                regexp = "^(OK|SENSOR_FAULT|SENSOR_CRC_ERROR)$",
                message = "rawStatus 仅允许 OK / SENSOR_FAULT / SENSOR_CRC_ERROR"
        )
        String rawStatus,

        Instant sampledAt
) {
}
