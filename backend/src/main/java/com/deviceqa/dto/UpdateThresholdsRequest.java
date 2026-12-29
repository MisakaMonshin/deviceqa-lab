package com.deviceqa.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public record UpdateThresholdsRequest(
        @NotNull(message = "tempMin 不能为空")
        BigDecimal tempMin,
        @NotNull(message = "tempMax 不能为空")
        BigDecimal tempMax,
        @NotNull(message = "humMin 不能为空")
        BigDecimal humMin,
        @NotNull(message = "humMax 不能为空")
        BigDecimal humMax,
        @NotNull(message = "heartbeatTimeoutSec 不能为空")
        @Min(value = 1, message = "heartbeatTimeoutSec 必须 >= 1")
        @Max(value = 3600, message = "heartbeatTimeoutSec 必须 <= 3600")
        Integer heartbeatTimeoutSec
) {
}
