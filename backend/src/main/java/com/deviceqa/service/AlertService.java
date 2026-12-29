package com.deviceqa.service;

import com.deviceqa.exception.AlertNotFoundException;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.AlertStatus;
import com.deviceqa.repository.AlertRepository;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertService {
    private final AlertRepository alertRepository;
    private final Clock clock;

    public AlertService(AlertRepository alertRepository, Clock clock) {
        this.alertRepository = alertRepository;
        this.clock = clock;
    }

    public List<AlertRecord> listAlerts(String deviceId, AlertStatus status, int limit) {
        if (limit < 1 || limit > 500) {
            throw new BusinessValidationException("INVALID_LIMIT", "limit 必须在 [1, 500] 之间");
        }
        return alertRepository.findAlerts(deviceId, status, limit);
    }

    @Transactional
    public AlertRecord ack(long alertId) {
        AlertRecord existing = alertRepository.findById(alertId)
                .orElseThrow(() -> new AlertNotFoundException(alertId));
        if (existing.status() == AlertStatus.OPEN) {
            alertRepository.ackAlert(alertId, clock.instant());
        }
        return alertRepository.findById(alertId)
                .orElseThrow(() -> new AlertNotFoundException(alertId));
    }
}
