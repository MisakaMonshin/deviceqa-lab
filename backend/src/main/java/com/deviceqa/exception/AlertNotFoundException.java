package com.deviceqa.exception;

public class AlertNotFoundException extends RuntimeException {
    private final long alertId;

    public AlertNotFoundException(long alertId) {
        super("Alert not found: " + alertId);
        this.alertId = alertId;
    }

    public long getAlertId() {
        return alertId;
    }
}
