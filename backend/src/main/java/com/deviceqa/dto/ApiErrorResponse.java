package com.deviceqa.dto;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
        String errorCode,
        String message,
        Instant timestamp,
        Map<String, Object> details
) {
    public static ApiErrorResponse of(String errorCode, String message) {
        return new ApiErrorResponse(errorCode, message, Instant.now(), Map.of());
    }

    public static ApiErrorResponse of(String errorCode, String message, Map<String, Object> details) {
        return new ApiErrorResponse(errorCode, message, Instant.now(), details);
    }
}
