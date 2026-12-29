package com.deviceqa.controller;

import com.deviceqa.service.QaReportService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/qa")
public class QaReportController {
    private final QaReportService qaReportService;

    public QaReportController(QaReportService qaReportService) {
        this.qaReportService = qaReportService;
    }

    @GetMapping("/latest-report")
    public Map<String, Object> latestReport() {
        return qaReportService.loadLatestReport();
    }
}
