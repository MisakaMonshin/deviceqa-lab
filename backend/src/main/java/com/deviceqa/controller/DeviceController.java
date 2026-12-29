package com.deviceqa.controller;

import com.deviceqa.dto.DeviceResponse;
import com.deviceqa.dto.RegisterDeviceRequest;
import com.deviceqa.dto.UpdateThresholdsRequest;
import com.deviceqa.model.TelemetryRecord;
import com.deviceqa.service.DeviceService;
import com.deviceqa.service.TelemetryService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
    private final DeviceService deviceService;
    private final TelemetryService telemetryService;

    public DeviceController(DeviceService deviceService, TelemetryService telemetryService) {
        this.deviceService = deviceService;
        this.telemetryService = telemetryService;
    }

    @PostMapping
    public ResponseEntity<DeviceResponse> register(@Valid @RequestBody RegisterDeviceRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(deviceService.register(request));
    }

    @GetMapping
    public List<DeviceResponse> listDevices() {
        return deviceService.listDevices();
    }

    @GetMapping("/{deviceId}")
    public DeviceResponse getDevice(@PathVariable String deviceId) {
        return deviceService.getDevice(deviceId);
    }

    @PutMapping("/{deviceId}/thresholds")
    public DeviceResponse updateThresholds(
            @PathVariable String deviceId,
            @Valid @RequestBody UpdateThresholdsRequest request
    ) {
        return deviceService.updateThresholds(deviceId, request);
    }

    @GetMapping("/{deviceId}/telemetry")
    public List<TelemetryRecord> getHistory(
            @PathVariable String deviceId,
            @RequestParam(required = false) String limit
    ) {
        return telemetryService.getHistory(deviceId, QueryLimit.parse(limit));
    }
}
