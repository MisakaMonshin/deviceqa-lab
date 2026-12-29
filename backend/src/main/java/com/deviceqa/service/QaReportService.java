package com.deviceqa.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class QaReportService {
    private final Path reportPath;
    private final boolean hardwareConnected;
    private final ObjectMapper objectMapper;

    public QaReportService(
            @Value("${deviceqa.report-path:../reports/latest_qa_summary.json}") String reportPath,
            @Value("${deviceqa.hardware-connected:false}") boolean hardwareConnected,
            ObjectMapper objectMapper
    ) {
        this.reportPath = Path.of(reportPath);
        this.hardwareConnected = hardwareConnected;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> loadLatestReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hardwareConnected", hardwareConnected);
        if (!Files.exists(reportPath)) {
            out.put("available", false);
            out.put("message", "尚未运行自动化测试，请执行 scripts/run_all_tests.ps1 生成真实报告");
            return out;
        }
        try {
            Map<String, Object> data = objectMapper.readValue(
                    Files.readString(reportPath),
                    new TypeReference<>() {}
            );
            out.put("available", true);
            out.put("summary", data);
            return out;
        } catch (IOException ex) {
            out.put("available", false);
            out.put("message", "测试报告文件解析失败：" + ex.getClass().getSimpleName());
            return out;
        }
    }
}
