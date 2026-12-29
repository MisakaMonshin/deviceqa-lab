package com.deviceqa.config;

import com.deviceqa.dto.ApiErrorResponse;
import com.deviceqa.exception.AlertNotFoundException;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.exception.DeviceAlreadyExistsException;
import com.deviceqa.exception.DeviceNotFoundException;
import com.deviceqa.exception.DuplicateTelemetryException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, Object> fieldErrors = new LinkedHashMap<>();
        for (FieldError err : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(err.getField(), err.getDefaultMessage());
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of("VALIDATION_ERROR", "请求参数校验失败", fieldErrors));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, IllegalArgumentException.class})
    public ResponseEntity<ApiErrorResponse> handleBadRequest(Exception ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of("INVALID_REQUEST", "请求格式或参数类型无效"));
    }

    @ExceptionHandler(BusinessValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleBusinessValidation(BusinessValidationException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(DeviceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleDeviceNotFound(DeviceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of("DEVICE_NOT_FOUND", ex.getMessage(), Map.of("deviceId", ex.getDeviceId())));
    }

    @ExceptionHandler(AlertNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleAlertNotFound(AlertNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of("ALERT_NOT_FOUND", ex.getMessage(), Map.of("alertId", ex.getAlertId())));
    }

    @ExceptionHandler(DeviceAlreadyExistsException.class)
    public ResponseEntity<ApiErrorResponse> handleDeviceExists(DeviceAlreadyExistsException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of("DEVICE_ALREADY_EXISTS", ex.getMessage(), Map.of("deviceId", ex.getDeviceId())));
    }

    @ExceptionHandler(DuplicateTelemetryException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateTelemetry(DuplicateTelemetryException ex) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("deviceId", ex.getDeviceId());
        details.put("seqNo", ex.getSeqNo());
        if (ex.getExistingTelemetryId() != null) {
            details.put("existingTelemetryId", ex.getExistingTelemetryId());
        }
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of("DUPLICATE_SEQ_NO", "检测到重复遥测序号，已按幂等规则拒绝重复入库", details));
    }

    @ExceptionHandler({DataAccessException.class, org.springframework.transaction.CannotCreateTransactionException.class})
    public ResponseEntity<ApiErrorResponse> handleDataAccess(Exception ex) {
        // 严禁把底层 SQL / 主机 / 凭据细节泄露给客户端
        log.error("Database access failure: {}", ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiErrorResponse.of("DB_UNAVAILABLE", "数据库暂不可用，请检查 MySQL 服务状态后重试"));
    }
}
