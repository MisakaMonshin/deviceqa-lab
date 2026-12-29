package com.deviceqa.controller;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/health")
public class HealthController {
    private final JdbcTemplate jdbcTemplate;

    public HealthController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now());
        try {
            Integer ok = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            String product = jdbcTemplate.execute(
                    (java.sql.Connection con) -> con.getMetaData().getDatabaseProductName()
            );
            body.put("status", (ok != null && ok == 1) ? "UP" : "DOWN");
            body.put("database", (ok != null && ok == 1) ? "UP" : "DOWN");
            body.put("dbProduct", product != null ? product : "UNKNOWN");
            return ResponseEntity.ok(body);
        } catch (DataAccessException ex) {
            body.put("status", "DOWN");
            body.put("database", "DOWN");
            body.put("errorCode", "DB_UNAVAILABLE");
            body.put("message", "数据库探针失败，请检查 MySQL 服务");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }
    }
}
