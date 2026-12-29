package com.deviceqa.dto;

import com.deviceqa.model.SourceType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record RegisterDeviceRequest(
        @NotBlank(message = "deviceId 不能为空")
        @Size(max = 64, message = "deviceId 长度不能超过 64")
        @Pattern(regexp = "^[a-zA-Z0-9._-]+$", message = "deviceId 仅允许字母、数字、点、下划线与连字符")
        String deviceId,

        @NotBlank(message = "deviceName 不能为空")
        @Size(max = 128, message = "deviceName 长度不能超过 128")
        String deviceName,

        @Size(max = 64, message = "model 长度不能超过 64")
        String model,

        @NotNull(message = "sourceType 不能为空，仅支持 SIMULATED 或 HARDWARE_ESP32S3")
        SourceType sourceType,

        @Size(max = 32, message = "firmwareVersion 长度不能超过 32")
        String firmwareVersion,

        BigDecimal tempMin,
        BigDecimal tempMax,
        BigDecimal humMin,
        BigDecimal humMax,

        @Min(value = 1, message = "heartbeatTimeoutSec 必须 >= 1")
        @Max(value = 3600, message = "heartbeatTimeoutSec 必须 <= 3600")
        Integer heartbeatTimeoutSec
) {
}
