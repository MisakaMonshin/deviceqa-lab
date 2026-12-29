package com.deviceqa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.http.MediaType;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.deviceqa.dto.DeviceResponse;
import com.deviceqa.dto.RegisterDeviceRequest;
import com.deviceqa.dto.TelemetryIngestRequest;
import com.deviceqa.dto.TelemetryIngestResponse;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.exception.DeviceAlreadyExistsException;
import com.deviceqa.exception.DuplicateTelemetryException;
import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.AlertSeverity;
import com.deviceqa.model.AlertStatus;
import com.deviceqa.model.AlertType;
import com.deviceqa.model.DeviceStatus;
import com.deviceqa.model.SourceType;
import com.deviceqa.service.AlertService;
import com.deviceqa.service.DeviceService;
import com.deviceqa.service.TelemetryService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@ActiveProfiles("test")
class DeviceQaServiceTest {

    static class MutableClock extends Clock {
        private final AtomicReference<Instant> current;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.current = new AtomicReference<>(initial);
            this.zone = zone;
        }

        void set(Instant instant) {
            current.set(instant);
        }

        void advance(Duration duration) {
            current.updateAndGet(t -> t.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(current.get(), zone);
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired
    private DeviceService deviceService;
    @Autowired
    private TelemetryService telemetryService;
    @Autowired
    private AlertService alertService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private MutableClock clock;

    @Autowired
    private org.springframework.test.web.servlet.MockMvc mvc;

    @BeforeEach
    void resetDatabase() {
        jdbcTemplate.execute("DELETE FROM alerts");
        jdbcTemplate.execute("DELETE FROM telemetry_records");
        jdbcTemplate.execute("DELETE FROM devices");
        clock.set(Instant.parse("2026-12-29T06:00:00Z"));
    }

    private void registerSimDevice(String id, int timeoutSec) {
        deviceService.register(new RegisterDeviceRequest(
                id,
                "Test Sim Device " + id,
                "ESP32-S3 + AHT20 (SIMULATED)",
                SourceType.SIMULATED,
                "sim-0.1.0",
                new BigDecimal("15.00"),
                new BigDecimal("30.00"),
                new BigDecimal("25.00"),
                new BigDecimal("80.00"),
                timeoutSec
        ));
    }

    @Test
    void registerDevice_duplicateReturnsConflictException() {
        registerSimDevice("sim-dup-01", 15);
        assertThrows(DeviceAlreadyExistsException.class, () -> registerSimDevice("sim-dup-01", 15));
    }

    @Test
    void ingest_thresholdBoundary_strictOpenInterval() {
        registerSimDevice("sim-bnd-01", 15);

        // 恰好等于 tempMax=30.00 和 humMax=80.00 -> 不应触发告警
        TelemetryIngestResponse safe = telemetryService.ingest(new TelemetryIngestRequest(
                "sim-bnd-01", 1L, SourceType.SIMULATED,
                new BigDecimal("30.00"), new BigDecimal("80.00"),
                3300, -55, "OK", clock.instant()
        ));
        assertTrue(safe.triggeredAlerts().isEmpty());

        // 超过阈值 +0.01 -> 必须触发 WARN
        TelemetryIngestResponse overWarn = telemetryService.ingest(new TelemetryIngestRequest(
                "sim-bnd-01", 2L, SourceType.SIMULATED,
                new BigDecimal("30.01"), new BigDecimal("80.01"),
                3300, -55, "OK", clock.instant()
        ));
        assertEquals(2, overWarn.triggeredAlerts().size());
        assertTrue(overWarn.triggeredAlerts().stream().allMatch(a -> a.severity() == AlertSeverity.WARN));

        // 超过 tempMax + 5.00 -> CRITICAL
        TelemetryIngestResponse overCrit = telemetryService.ingest(new TelemetryIngestRequest(
                "sim-bnd-01", 3L, SourceType.SIMULATED,
                new BigDecimal("35.00"), new BigDecimal("50.00"),
                3300, -55, "OK", clock.instant()
        ));
        assertEquals(1, overCrit.triggeredAlerts().size());
        assertEquals(AlertType.TEMP_HIGH, overCrit.triggeredAlerts().get(0).alertType());
        assertEquals(AlertSeverity.CRITICAL, overCrit.triggeredAlerts().get(0).severity());
    }

    @Test
    void ingest_duplicateSeqNo_rollsBackWithoutDuplicateAlerts() {
        registerSimDevice("sim-idemp-01", 15);

        TelemetryIngestRequest req = new TelemetryIngestRequest(
                "sim-idemp-01", 10L, SourceType.SIMULATED,
                new BigDecimal("36.50"), new BigDecimal("50.00"),
                3300, -50, "OK", clock.instant()
        );
        TelemetryIngestResponse first = telemetryService.ingest(req);
        assertEquals(1, first.triggeredAlerts().size());

        DuplicateTelemetryException dup = assertThrows(
                DuplicateTelemetryException.class,
                () -> telemetryService.ingest(req)
        );
        assertEquals(first.telemetry().id(), dup.getExistingTelemetryId());

        Integer telemetryCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM telemetry_records WHERE device_id = ?", Integer.class, "sim-idemp-01");
        Integer alertCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alerts WHERE device_id = ?", Integer.class, "sim-idemp-01");
        assertEquals(1, telemetryCount);
        assertEquals(1, alertCount);
    }

    @Test
    void heartbeatTimeout_marksOfflineWithSingleAlert_andRecoversOnline() {
        registerSimDevice("sim-hb-01", 10);
        assertEquals(DeviceStatus.NEVER_SEEN, deviceService.getDevice("sim-hb-01").status());

        telemetryService.ingest(new TelemetryIngestRequest(
                "sim-hb-01", 1L, SourceType.SIMULATED,
                new BigDecimal("24.00"), new BigDecimal("50.00"),
                3300, -58, "OK", clock.instant()
        ));
        assertEquals(DeviceStatus.ONLINE, deviceService.getDevice("sim-hb-01").status());

        // 推进 10s（未超过阈值）仍 ONLINE
        clock.advance(Duration.ofSeconds(10));
        assertEquals(DeviceStatus.ONLINE, deviceService.getDevice("sim-hb-01").status());

        // 再推进 1s（总静默 11s > 10s）-> OFFLINE 并生成 1 条告警
        clock.advance(Duration.ofSeconds(1));
        DeviceResponse offline1 = deviceService.getDevice("sim-hb-01");
        DeviceResponse offline2 = deviceService.getDevice("sim-hb-01");
        assertEquals(DeviceStatus.OFFLINE, offline1.status());
        assertEquals(DeviceStatus.OFFLINE, offline2.status());

        List<AlertRecord> offlineAlerts = alertService.listAlerts("sim-hb-01", AlertStatus.OPEN, 50);
        assertEquals(1, offlineAlerts.size());
        assertEquals(AlertType.DEVICE_OFFLINE, offlineAlerts.get(0).alertType());

        // 重连上报新 seqNo -> 恢复 ONLINE，且可 ACK 告警
        telemetryService.ingest(new TelemetryIngestRequest(
                "sim-hb-01", 2L, SourceType.SIMULATED,
                new BigDecimal("24.50"), new BigDecimal("51.00"),
                3300, -57, "OK", clock.instant()
        ));
        assertEquals(DeviceStatus.ONLINE, deviceService.getDevice("sim-hb-01").status());
        AlertRecord acked = alertService.ack(offlineAlerts.get(0).id());
        assertEquals(AlertStatus.ACKED, acked.status());
    }

    @Test
    void ingest_sensorFaultAndSourceMismatchRules() {
        registerSimDevice("sim-fault-01", 15);

        // sourceType 不匹配必须拒绝
        BusinessValidationException mismatch = assertThrows(
                BusinessValidationException.class,
                () -> telemetryService.ingest(new TelemetryIngestRequest(
                        "sim-fault-01", 1L, SourceType.HARDWARE_ESP32S3,
                        new BigDecimal("24.00"), new BigDecimal("50.00"),
                        3300, -55, "OK", clock.instant()
                ))
        );
        assertEquals("SOURCE_TYPE_MISMATCH", mismatch.getErrorCode());

        // 超出 AHT20 物理量程必须拒绝
        BusinessValidationException oob = assertThrows(
                BusinessValidationException.class,
                () -> telemetryService.ingest(new TelemetryIngestRequest(
                        "sim-fault-01", 2L, SourceType.SIMULATED,
                        new BigDecimal("85.01"), new BigDecimal("50.00"),
                        3300, -55, "OK", clock.instant()
                ))
        );
        assertEquals("OUT_OF_PHYSICAL_RANGE", oob.getErrorCode());

        // SENSOR_FAULT 允许温湿度为空并生成 CRITICAL 告警
        TelemetryIngestResponse faultResp = telemetryService.ingest(new TelemetryIngestRequest(
                "sim-fault-01", 3L, SourceType.SIMULATED,
                null, null, 3300, -55, "SENSOR_FAULT", clock.instant()
        ));
        assertEquals(1, faultResp.triggeredAlerts().size());
        assertEquals(AlertType.SENSOR_FAULT, faultResp.triggeredAlerts().get(0).alertType());
        assertEquals(AlertSeverity.CRITICAL, faultResp.triggeredAlerts().get(0).severity());
    }

    @Test
    void thresholdsAndLimits() throws Exception {
        registerSimDevice("sim", 10);
        String url = "/api/v1/devices/sim/thresholds";
        String body = """
                {"tempMin":0,"tempMax":30,"humMin":0,"humMax":100,"heartbeatTimeoutSec":2}
                """;
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tempMax").value(30));
        for (String bad : List.of("0", "-1", "86", "0.001", "1e100", "null")) {
            mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(body.replace("30", bad)))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(new BigDecimal("30.00"), deviceService.getDevice("sim").tempMax());
        for (String endpoint : List.of("/api/v1/alerts", "/api/v1/devices/sim/telemetry")) {
            for (String limit : List.of("", "-1", "0", "501", "x")) {
                mvc.perform(get(endpoint).param("limit", limit)).andExpect(status().isBadRequest());
            }
        }
    }

    @Test
    void crcAndInvalidMeasurements() throws Exception {
        registerSimDevice("sim", 10);
        String base = """
                {"deviceId":"sim","seqNo":1,"sourceType":"SIMULATED","rawStatus":"SENSOR_CRC_ERROR",%s}
                """;
        for (String field : List.of("\"temperatureC\":1e200", "\"humidityPct\":0.001",
                "\"batteryMv\":\"\"", "\"rssiDbm\":2.5", "\"sampledAt\":\"0999-01-01T00:00:00Z\"")) {
            mvc.perform(post("/api/v1/telemetry").contentType(MediaType.APPLICATION_JSON).content(base.formatted(field)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/v1/telemetry").contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted("\"temperatureC\":null")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.triggeredAlerts.length()").value(1))
                .andExpect(jsonPath("$.triggeredAlerts[0].alertType").value("SENSOR_FAULT"))
                .andExpect(jsonPath("$.triggeredAlerts[0].severity").value("CRITICAL"));
    }

    @Test
    void heartbeatDoesNotRegressWhenClockMovesBack() {
        registerSimDevice("sim", 10);
        Instant first = clock.instant();
        for (long seq = 1; seq <= 2; seq++) {
            telemetryService.ingest(new TelemetryIngestRequest("sim", seq, SourceType.SIMULATED,
                    BigDecimal.ZERO, BigDecimal.ZERO, null, null, "OK", clock.instant()));
            clock.advance(Duration.ofSeconds(-1));
        }
        assertEquals(first, deviceService.getDevice("sim").lastSeenAt());
        assertEquals(2L, telemetryService.getHistory("sim", 1).getFirst().seqNo());
    }

    @Test
    void concurrentOfflineReadsAfterLongSilence() throws Exception {
        registerSimDevice("sim", 10);
        telemetryService.ingest(new TelemetryIngestRequest("sim", 1L, SourceType.SIMULATED,
                BigDecimal.ZERO, BigDecimal.ZERO, null, null, "OK", clock.instant()));
        clock.advance(Duration.ofDays(14));
        var start = new CyclicBarrier(8);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = new java.util.ArrayList<Future<DeviceStatus>>();
            for (int i = 0; i < 8; i++) {
                boolean list = i % 2 == 0;
                tasks.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return (list ? deviceService.listDevices().getFirst() : deviceService.getDevice("sim")).status();
                }));
            }
            for (var task : tasks) {
                assertEquals(DeviceStatus.OFFLINE, task.get(10, TimeUnit.SECONDS));
            }
        }
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alerts WHERE alert_type='DEVICE_OFFLINE'", Integer.class));
    }

    @Test
    void listDevices_batchAggregationMatchesPerDeviceState() {
        registerSimDevice("sim-a-online", 30);
        registerSimDevice("sim-b-offline", 10);
        registerSimDevice("sim-c-never", 15);

        // sim-a-online: 2 条遥测，第 2 条同时触发 TEMP_HIGH 与 HUM_HIGH，确认其中 1 条后仅剩 1 条 OPEN
        telemetryService.ingest(new TelemetryIngestRequest(
                "sim-a-online", 1L, SourceType.SIMULATED,
                new BigDecimal("22.00"), new BigDecimal("50.00"),
                3300, -55, "OK", clock.instant()
        ));
        // sim-b-offline: 1 条正常遥测，随后推进时钟 30s 触发超时离线
        telemetryService.ingest(new TelemetryIngestRequest(
                "sim-b-offline", 1L, SourceType.SIMULATED,
                new BigDecimal("24.00"), new BigDecimal("48.00"),
                3300, -58, "OK", clock.instant()
        ));
        clock.advance(Duration.ofSeconds(30));
        TelemetryIngestResponse latestOnline = telemetryService.ingest(new TelemetryIngestRequest(
                "sim-a-online", 2L, SourceType.SIMULATED,
                new BigDecimal("33.50"), new BigDecimal("85.00"),
                3290, -52, "OK", clock.instant()
        ));
        assertEquals(2, latestOnline.triggeredAlerts().size());
        alertService.ack(latestOnline.triggeredAlerts().getFirst().id());

        List<DeviceResponse> list = deviceService.listDevices();
        assertEquals(List.of("sim-a-online", "sim-b-offline", "sim-c-never"),
                list.stream().map(DeviceResponse::deviceId).toList());

        DeviceResponse a = list.get(0);
        assertEquals(DeviceStatus.ONLINE, a.status());
        assertEquals(new BigDecimal("33.50"), a.latestTemperatureC());
        assertEquals(new BigDecimal("85.00"), a.latestHumidityPct());
        assertEquals(1L, a.openAlertCount());

        DeviceResponse b = list.get(1);
        assertEquals(DeviceStatus.OFFLINE, b.status());
        assertEquals(new BigDecimal("24.00"), b.latestTemperatureC());
        assertEquals(new BigDecimal("48.00"), b.latestHumidityPct());
        assertEquals(1L, b.openAlertCount());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alerts WHERE device_id='sim-b-offline' AND alert_type='DEVICE_OFFLINE'",
                Integer.class));

        DeviceResponse c = list.get(2);
        assertEquals(DeviceStatus.NEVER_SEEN, c.status());
        assertEquals(null, c.latestTemperatureC());
        assertEquals(null, c.latestHumidityPct());
        assertEquals(0L, c.openAlertCount());

        for (DeviceResponse listed : list) {
            assertEquals(deviceService.getDevice(listed.deviceId()), listed);
        }
    }
}
