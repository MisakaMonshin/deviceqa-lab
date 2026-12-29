package com.deviceqa;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deviceqa.controller.AlertController;
import com.deviceqa.controller.DeviceController;
import com.deviceqa.controller.HealthController;
import com.deviceqa.controller.QaReportController;
import com.deviceqa.controller.TelemetryController;
import com.deviceqa.dto.DeviceResponse;
import com.deviceqa.exception.AlertNotFoundException;
import com.deviceqa.exception.DeviceNotFoundException;
import com.deviceqa.exception.DuplicateTelemetryException;
import com.deviceqa.model.DeviceStatus;
import com.deviceqa.model.SourceType;
import com.deviceqa.service.AlertService;
import com.deviceqa.service.DeviceService;
import com.deviceqa.service.QaReportService;
import com.deviceqa.service.TelemetryService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        HealthController.class,
        DeviceController.class,
        TelemetryController.class,
        AlertController.class,
        QaReportController.class
})
class DeviceQaApiMockMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;
    @MockitoBean
    private DeviceService deviceService;
    @MockitoBean
    private TelemetryService telemetryService;
    @MockitoBean
    private AlertService alertService;
    @MockitoBean
    private QaReportService qaReportService;

    @Test
    void health_dbDown_returns503WithoutLeakingSecrets() throws Exception {
        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new CannotGetJdbcConnectionException("Simulated DB down"));

        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.database").value("DOWN"))
                .andExpect(jsonPath("$.errorCode").value("DB_UNAVAILABLE"));
    }

    @Test
    void registerDevice_invalidPayload_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/devices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"\",\"deviceName\":\"bad\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void registerDevice_valid_returns201() throws Exception {
        Instant now = Instant.parse("2026-12-29T06:00:00Z");
        when(deviceService.register(any())).thenReturn(new DeviceResponse(
                "sim-mvc-01", "MVC Sim", "ESP32-S3 + AHT20", SourceType.SIMULATED, "sim-0.1.0",
                DeviceStatus.NEVER_SEEN,
                new BigDecimal("15.00"), new BigDecimal("32.00"),
                new BigDecimal("25.00"), new BigDecimal("80.00"),
                15, null, now, now, null, null, null, 0L
        ));

        mockMvc.perform(post("/api/v1/devices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "deviceId": "sim-mvc-01",
                                  "deviceName": "MVC Sim",
                                  "sourceType": "SIMULATED"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deviceId").value("sim-mvc-01"))
                .andExpect(jsonPath("$.sourceType").value("SIMULATED"));
    }

    @Test
    void getDevice_notFound_returns404() throws Exception {
        when(deviceService.getDevice("missing")).thenThrow(new DeviceNotFoundException("missing"));
        mockMvc.perform(get("/api/v1/devices/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("DEVICE_NOT_FOUND"));
    }

    @Test
    void ingest_duplicate_returns409() throws Exception {
        when(telemetryService.ingest(any()))
                .thenThrow(new DuplicateTelemetryException("sim-01", 7L, 42L));

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "deviceId": "sim-01",
                                  "seqNo": 7,
                                  "sourceType": "SIMULATED",
                                  "temperatureC": 25.0,
                                  "humidityPct": 50.0,
                                  "rawStatus": "OK"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_SEQ_NO"))
                .andExpect(jsonPath("$.details.existingTelemetryId").value(42));
    }

    @Test
    void ack_missingAlert_returns404() throws Exception {
        when(alertService.ack(999L)).thenThrow(new AlertNotFoundException(999L));
        mockMvc.perform(post("/api/v1/alerts/999/ack"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ALERT_NOT_FOUND"));
    }

    @Test
    void telemetry_dbFailure_returns503() throws Exception {
        when(telemetryService.ingest(any()))
                .thenThrow(new CannotGetJdbcConnectionException("DB down"));

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "deviceId": "sim-01",
                                  "seqNo": 1,
                                  "sourceType": "SIMULATED",
                                  "temperatureC": 25.0,
                                  "humidityPct": 50.0,
                                  "rawStatus": "OK"
                                }
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("DB_UNAVAILABLE"));
    }

    @Test
    void transactionStartupFailureIsSanitized() throws Exception {
        when(deviceService.listDevices()).thenThrow(
                new org.springframework.transaction.CannotCreateTransactionException("internal-marker"));
        mockMvc.perform(get("/api/v1/devices"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("DB_UNAVAILABLE"))
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertFalse(
                        result.getResponse().getContentAsString().contains("internal-marker")));
    }

    @Test
    void latestReport_passthrough() throws Exception {
        when(qaReportService.loadLatestReport())
                .thenReturn(Map.of("available", false, "hardwareConnected", false));
        mockMvc.perform(get("/api/v1/qa/latest-report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.hardwareConnected").value(false));
    }
}
