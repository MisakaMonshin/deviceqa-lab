package com.deviceqa.exception;

public class DuplicateTelemetryException extends RuntimeException {
    private final String deviceId;
    private final long seqNo;
    private final Long existingTelemetryId;

    public DuplicateTelemetryException(String deviceId, long seqNo, Long existingTelemetryId) {
        super("Duplicate telemetry seqNo=" + seqNo + " for device=" + deviceId);
        this.deviceId = deviceId;
        this.seqNo = seqNo;
        this.existingTelemetryId = existingTelemetryId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public long getSeqNo() {
        return seqNo;
    }

    public Long getExistingTelemetryId() {
        return existingTelemetryId;
    }
}
