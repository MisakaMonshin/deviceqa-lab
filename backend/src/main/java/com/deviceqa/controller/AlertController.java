package com.deviceqa.controller;

import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.AlertStatus;
import com.deviceqa.service.AlertService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {
    private final AlertService alertService;

    public AlertController(AlertService alertService) {
        this.alertService = alertService;
    }

    @GetMapping
    public List<AlertRecord> listAlerts(
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) AlertStatus status,
            @RequestParam(required = false) String limit
    ) {
        return alertService.listAlerts(deviceId, status, QueryLimit.parse(limit));
    }

    @PostMapping("/{id}/ack")
    public AlertRecord ack(@PathVariable long id) {
        return alertService.ack(id);
    }
}
