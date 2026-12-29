package com.deviceqa.service;

import com.deviceqa.dto.DeviceResponse;
import com.deviceqa.dto.RegisterDeviceRequest;
import com.deviceqa.dto.UpdateThresholdsRequest;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.exception.DeviceAlreadyExistsException;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeviceService {
    private static final BigDecimal DEFAULT_TEMP_MIN = new BigDecimal("15.00");
    private static final BigDecimal DEFAULT_TEMP_MAX = new BigDecimal("32.00");
    private static final BigDecimal DEFAULT_HUM_MIN = new BigDecimal("25.00");
    private static final BigDecimal DEFAULT_HUM_MAX = new BigDecimal("80.00");
    private static final int DEFAULT_HEARTBEAT_TIMEOUT_SEC = 15;

    private final DeviceRepository deviceRepository;
    private final TelemetryRepository telemetryRepository;
    private final AlertRepository alertRepository;
    private final Clock clock;

    public DeviceService(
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

    @Transactional
    public DeviceResponse register(RegisterDeviceRequest req) {
        BigDecimal tempMin = req.tempMin() != null ? req.tempMin() : DEFAULT_TEMP_MIN;
        BigDecimal tempMax = req.tempMax() != null ? req.tempMax() : DEFAULT_TEMP_MAX;
        BigDecimal humMin = req.humMin() != null ? req.humMin() : DEFAULT_HUM_MIN;
        BigDecimal humMax = req.humMax() != null ? req.humMax() : DEFAULT_HUM_MAX;
        int timeoutSec = req.heartbeatTimeoutSec() != null ? req.heartbeatTimeoutSec() : DEFAULT_HEARTBEAT_TIMEOUT_SEC;

        validateThresholdRanges(tempMin, tempMax, humMin, humMax, timeoutSec);

        Instant now = clock.instant();
        Device device = new Device(
                req.deviceId(),
                req.deviceName(),
                req.model() != null && !req.model().isBlank() ? req.model() : "ESP32-S3 + AHT20",
                req.sourceType(),
                req.firmwareVersion() != null && !req.firmwareVersion().isBlank() ? req.firmwareVersion() : "sim-0.1.0",
                tempMin,
                tempMax,
                humMin,
                humMax,
                timeoutSec,
                null,
                now,
                now
        );
        try {
            deviceRepository.insert(device);
        } catch (DuplicateKeyException ex) {
            throw new DeviceAlreadyExistsException(req.deviceId());
        }
        return toResponse(device, now, false);
    }

    // 等待行锁后须能读到其他事务刚提交的告警。列表按设备 ID 顺序加锁，并用批量聚合避免 1+2N 查询。
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public List<DeviceResponse> listDevices() {
        List<Device> devices = deviceRepository.findAll();
        if (devices.isEmpty()) {
            return List.of();
        }
        Instant now = clock.instant();
        List<Device> resolvedDevices = new ArrayList<>(devices.size());
        List<DeviceStatus> resolvedStatuses = new ArrayList<>(devices.size());
        for (Device device : devices) {
            DeviceStatus status = computeStatus(device, now);
            if (status == DeviceStatus.OFFLINE) {
                Optional<Device> locked = deviceRepository.lockById(device.deviceId());
                if (locked.isEmpty()) {
                    continue;
                }
                device = locked.get();
                Instant lockNow = clock.instant();
                status = computeStatus(device, lockNow);
                if (status == DeviceStatus.OFFLINE) {
                    ensureOfflineAlertExists(device, lockNow);
                }
            }
            resolvedDevices.add(device);
            resolvedStatuses.add(status);
        }
        if (resolvedDevices.isEmpty()) {
            return List.of();
        }
        // 在离线告警幂等落库之后再统一批量聚合，确保新生成的 DEVICE_OFFLINE 立即计入本次响应。
        Map<String, TelemetryRecord> latestByDevice = telemetryRepository.findLatestByAllDevices();
        Map<String, Long> openAlertsByDevice = alertRepository.countOpenByAllDevices();
        List<DeviceResponse> responses = new ArrayList<>(resolvedDevices.size());
        for (int i = 0; i < resolvedDevices.size(); i++) {
            Device device = resolvedDevices.get(i);
            responses.add(buildResponse(
                    device,
                    resolvedStatuses.get(i),
                    Optional.ofNullable(latestByDevice.get(device.deviceId())),
                    openAlertsByDevice.getOrDefault(device.deviceId(), 0L)
            ));
        }
        return responses;
    }

    @Transactional
    public DeviceResponse getDevice(String deviceId) {
        Device device = deviceRepository.lockById(deviceId)
                .orElseThrow(() -> new DeviceNotFoundException(deviceId));
        return toResponse(device, clock.instant(), true);
    }

    @Transactional
    public DeviceResponse updateThresholds(String deviceId, UpdateThresholdsRequest req) {
        validateThresholdRanges(req.tempMin(), req.tempMax(), req.humMin(), req.humMax(), req.heartbeatTimeoutSec());
        Device existing = deviceRepository.lockById(deviceId)
                .orElseThrow(() -> new DeviceNotFoundException(deviceId));
        Instant now = clock.instant();
        deviceRepository.updateThresholds(
                existing.deviceId(),
                req.tempMin(),
                req.tempMax(),
                req.humMin(),
                req.humMax(),
                req.heartbeatTimeoutSec(),
                now
        );
        Device updated = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new DeviceNotFoundException(deviceId));
        return toResponse(updated, now, false);
    }

    public DeviceStatus computeStatus(Device device, Instant now) {
        if (device.lastSeenAt() == null) {
            return DeviceStatus.NEVER_SEEN;
        }
        Duration silence = Duration.between(device.lastSeenAt(), now);
        return silence.toMillis() > device.heartbeatTimeoutSec() * 1000L
                ? DeviceStatus.OFFLINE
                : DeviceStatus.ONLINE;
    }

    private DeviceResponse toResponse(Device device, Instant now, boolean recordOfflineAlert) {
        DeviceStatus status = computeStatus(device, now);
        if (recordOfflineAlert && status == DeviceStatus.OFFLINE) {
            device = deviceRepository.lockById(device.deviceId()).orElseThrow();
            now = clock.instant();
            status = computeStatus(device, now);
            if (status == DeviceStatus.OFFLINE) {
                ensureOfflineAlertExists(device, now);
            }
        }
        Optional<TelemetryRecord> latest = telemetryRepository.findLatestByDevice(device.deviceId());
        long openAlerts = alertRepository.countOpenByDevice(device.deviceId());
        return buildResponse(device, status, latest, openAlerts);
    }

    private DeviceResponse buildResponse(
            Device device, DeviceStatus status, Optional<TelemetryRecord> latest, long openAlerts
    ) {
        return new DeviceResponse(
                device.deviceId(),
                device.deviceName(),
                device.model(),
                device.sourceType(),
                device.firmwareVersion(),
                status,
                device.tempMin(),
                device.tempMax(),
                device.humMin(),
                device.humMax(),
                device.heartbeatTimeoutSec(),
                device.lastSeenAt(),
                device.createdAt(),
                device.updatedAt(),
                latest.map(TelemetryRecord::temperatureC).orElse(null),
                latest.map(TelemetryRecord::humidityPct).orElse(null),
                latest.map(TelemetryRecord::rawStatus).orElse(null),
                openAlerts
        );
    }

    private void ensureOfflineAlertExists(Device device, Instant now) {
        if (alertRepository.existsOpenByDeviceAndType(device.deviceId(), AlertType.DEVICE_OFFLINE)) {
            return;
        }
        long silenceSec = Duration.between(device.lastSeenAt(), now).toSeconds();
        alertRepository.insert(new AlertRecord(
                null,
                device.deviceId(),
                null,
                device.sourceType(),
                AlertType.DEVICE_OFFLINE,
                AlertSeverity.CRITICAL,
                // 旧库 DECIMAL(8,2) 最多容纳六位整数，完整秒数始终保留在消息里。
                silenceSec <= 999999 ? BigDecimal.valueOf(silenceSec) : null,
                BigDecimal.valueOf(device.heartbeatTimeoutSec()),
                String.format("设备心跳超时离线：已静默 %d 秒（阈值 %d 秒）", silenceSec, device.heartbeatTimeoutSec()),
                AlertStatus.OPEN,
                now,
                null
        ));
    }

    private void validateThresholdRanges(
            BigDecimal tempMin, BigDecimal tempMax, BigDecimal humMin, BigDecimal humMax, int timeoutSec
    ) {
        if (!TelemetryTxHelper.validTemperature(tempMin) || !TelemetryTxHelper.validTemperature(tempMax)
                || !TelemetryTxHelper.validHumidity(humMin) || !TelemetryTxHelper.validHumidity(humMax)) {
            throw new BusinessValidationException("INVALID_THRESHOLD", "阈值必须在传感器量程内且最多两位小数");
        }
        if (tempMin.compareTo(tempMax) >= 0) {
            throw new BusinessValidationException("INVALID_THRESHOLD", "tempMin 必须严格小于 tempMax");
        }
        if (humMin.compareTo(humMax) >= 0) {
            throw new BusinessValidationException("INVALID_THRESHOLD", "humMin 必须严格小于 humMax");
        }
        if (timeoutSec < 1 || timeoutSec > 3600) {
            throw new BusinessValidationException("INVALID_THRESHOLD", "heartbeatTimeoutSec 必须在 [1, 3600] 秒之间");
        }
    }
}
