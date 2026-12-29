package com.deviceqa.exception;

public class DeviceAlreadyExistsException extends RuntimeException {
    private final String deviceId;

    public DeviceAlreadyExistsException(String deviceId) {
        super("Device already exists: " + deviceId);
        this.deviceId = deviceId;
    }

    public String getDeviceId() {
        return deviceId;
    }
}
