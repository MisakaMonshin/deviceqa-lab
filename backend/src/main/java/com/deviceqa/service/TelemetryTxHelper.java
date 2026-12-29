package com.deviceqa.service;

import com.deviceqa.dto.TelemetryIngestRequest;
import com.deviceqa.dto.TelemetryIngestResponse;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.exception.DeviceNotFoundException;
import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.AlertSeverity;
import com.deviceqa.model.AlertStatus;
import com.deviceqa.model.AlertType;
import com.deviceqa.model.Device;
import com.deviceqa.model.DeviceStatus;
import com.deviceqa.model.TelemetryRecord;
import com.deviceqa.repository.AlertRepository;
import com.deviceqa.repository.DeviceRepository;
import com.deviceqa.repository.TelemetryRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 独立事务执行组件：由 TelemetryService（非事务方法）经 Spring 代理调用。
 * 这样在 (device_id, seq_no) 撞唯一索引抛出 DuplicateKeyException 时，
 * 内层事务会干净回滚，外层可安全查询已存在记录并返回 409 Conflict。
 */
@Component
public class TelemetryTxHelper {
    private static final BigDecimal AHT20_TEMP_MIN = new BigDecimal("-40.00");
    private static final BigDecimal AHT20_TEMP_MAX = new BigDecimal("85.00");
    private static final BigDecimal AHT20_HUM_MIN = new BigDecimal("0.00");
    private static final BigDecimal AHT20_HUM_MAX = new BigDecimal("100.00");
    private static final BigDecimal CRITICAL_MARGIN_C = new BigDecimal("5.00");
    private static final BigDecimal CRITICAL_MARGIN_RH = new BigDecimal("10.00");

    private final DeviceRepository deviceRepository;
    private final TelemetryRepository telemetryRepository;
    private final AlertRepository alertRepository;
    private final Clock clock;

    public TelemetryTxHelper(
            DeviceRepository deviceRepository,
            TelemetryRepository telemetryRepository,
            AlertRepository alertRepository,
            Clock clock
    ) {
        this.deviceRepository = deviceRepository;
        this.telemetryRepository = telemetryRepository;
        this.alertRepository = alertRepository;
        this.clock = clock;
    }

    static boolean validTemperature(BigDecimal value) {
        return value.scale() >= -2 && value.scale() <= 2 && value.compareTo(AHT20_TEMP_MIN) >= 0 && value.compareTo(AHT20_TEMP_MAX) <= 0;
    }

    static boolean validHumidity(BigDecimal value) {
        return value.scale() >= -2 && value.scale() <= 2 && value.compareTo(AHT20_HUM_MIN) >= 0 && value.compareTo(AHT20_HUM_MAX) <= 0;
    }

    @Transactional
    public TelemetryIngestResponse ingestTx(TelemetryIngestRequest req) {
        Device device = deviceRepository.lockById(req.deviceId())
                .orElseThrow(() -> new DeviceNotFoundException(req.deviceId()));

        // 严禁把模拟数据写入真机设备记录，或把真机数据写入模拟设备记录
        if (device.sourceType() != req.sourceType()) {
            throw new BusinessValidationException(
                    "SOURCE_TYPE_MISMATCH",
                    String.format("数据来源不匹配：设备 %s 注册为 %s，但上报携带 %s",
                            device.deviceId(), device.sourceType(), req.sourceType())
            );
        }

        String rawStatus = (req.rawStatus() == null || req.rawStatus().isBlank()) ? "OK" : req.rawStatus();
        boolean isSensorFault = !"OK".equals(rawStatus);

        if (!isSensorFault && (req.temperatureC() == null || req.humidityPct() == null)) {
            throw new BusinessValidationException("MISSING_MEASUREMENT", "正常上报必须包含温湿度");
        }
        if ((req.temperatureC() != null && !validTemperature(req.temperatureC()))
                || (req.humidityPct() != null && !validHumidity(req.humidityPct()))) {
            throw new BusinessValidationException("OUT_OF_PHYSICAL_RANGE", "温度须在 [-40,85]、湿度在 [0,100] 且最多两位小数");
        }
        Instant receivedAt = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        if (device.lastSeenAt() != null && receivedAt.isBefore(device.lastSeenAt())) {
            receivedAt = device.lastSeenAt();
        }
        Instant sampledAt = req.sampledAt() != null ? req.sampledAt() : receivedAt;
        if (sampledAt.isBefore(Instant.parse("1000-01-02T00:00:00Z"))
                || !sampledAt.isBefore(Instant.parse("9999-12-31T00:00:00Z"))) {
            throw new BusinessValidationException("INVALID_SAMPLE_TIME", "采样时间超出数据库安全范围");
        }
        sampledAt = sampledAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        TelemetryRecord saved = telemetryRepository.insert(new TelemetryRecord(
                null,
                device.deviceId(),
                req.seqNo(),
                req.sourceType(),
                req.temperatureC(),
                req.humidityPct(),
                req.batteryMv(),
                req.rssiDbm(),
                rawStatus,
                sampledAt,
                receivedAt
        ));

        deviceRepository.updateLastSeen(device.deviceId(), receivedAt);

        List<AlertRecord> alerts = evaluateAlerts(device, saved, receivedAt);
        return new TelemetryIngestResponse(saved, alerts, DeviceStatus.ONLINE.name());
    }

    private List<AlertRecord> evaluateAlerts(Device device, TelemetryRecord record, Instant now) {
        List<AlertRecord> triggered = new ArrayList<>();
        if (!"OK".equals(record.rawStatus())) {
            triggered.add(alertRepository.insert(new AlertRecord(
                    null,
                    device.deviceId(),
                    record.id(),
                    record.sourceType(),
                    AlertType.SENSOR_FAULT,
                    AlertSeverity.CRITICAL,
                    null,
                    null,
                    "传感器上报异常状态：" + record.rawStatus(),
                    AlertStatus.OPEN,
                    now,
                    null
            )));
            return triggered;
        }

        BigDecimal t = record.temperatureC();
        BigDecimal h = record.humidityPct();

        // 严格开区间：等于阈值本身为边界安全值不告警
        if (t.compareTo(device.tempMax()) > 0) {
            AlertSeverity sev = t.subtract(device.tempMax()).compareTo(CRITICAL_MARGIN_C) >= 0
                    ? AlertSeverity.CRITICAL : AlertSeverity.WARN;
            triggered.add(alertRepository.insert(new AlertRecord(
                    null, device.deviceId(), record.id(), record.sourceType(),
                    AlertType.TEMP_HIGH, sev, t, device.tempMax(),
                    String.format("温度超上限：%s °C > %s °C", t.toPlainString(), device.tempMax().toPlainString()),
                    AlertStatus.OPEN, now, null
            )));
        } else if (t.compareTo(device.tempMin()) < 0) {
            AlertSeverity sev = device.tempMin().subtract(t).compareTo(CRITICAL_MARGIN_C) >= 0
                    ? AlertSeverity.CRITICAL : AlertSeverity.WARN;
            triggered.add(alertRepository.insert(new AlertRecord(
                    null, device.deviceId(), record.id(), record.sourceType(),
                    AlertType.TEMP_LOW, sev, t, device.tempMin(),
                    String.format("温度低于下限：%s °C < %s °C", t.toPlainString(), device.tempMin().toPlainString()),
                    AlertStatus.OPEN, now, null
            )));
        }

        if (h.compareTo(device.humMax()) > 0) {
            AlertSeverity sev = h.subtract(device.humMax()).compareTo(CRITICAL_MARGIN_RH) >= 0
                    ? AlertSeverity.CRITICAL : AlertSeverity.WARN;
            triggered.add(alertRepository.insert(new AlertRecord(
                    null, device.deviceId(), record.id(), record.sourceType(),
                    AlertType.HUM_HIGH, sev, h, device.humMax(),
                    String.format("湿度超上限：%s %%RH > %s %%RH", h.toPlainString(), device.humMax().toPlainString()),
                    AlertStatus.OPEN, now, null
            )));
        } else if (h.compareTo(device.humMin()) < 0) {
            AlertSeverity sev = device.humMin().subtract(h).compareTo(CRITICAL_MARGIN_RH) >= 0
                    ? AlertSeverity.CRITICAL : AlertSeverity.WARN;
            triggered.add(alertRepository.insert(new AlertRecord(
                    null, device.deviceId(), record.id(), record.sourceType(),
                    AlertType.HUM_LOW, sev, h, device.humMin(),
                    String.format("湿度低于下限：%s %%RH < %s %%RH", h.toPlainString(), device.humMin().toPlainString()),
                    AlertStatus.OPEN, now, null
            )));
        }
        return triggered;
    }
}
