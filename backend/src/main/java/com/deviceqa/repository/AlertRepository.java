package com.deviceqa.repository;

import com.deviceqa.model.AlertRecord;
import com.deviceqa.model.AlertSeverity;
import com.deviceqa.model.AlertStatus;
import com.deviceqa.model.AlertType;
import com.deviceqa.model.SourceType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class AlertRepository {
    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<AlertRecord> ROW_MAPPER = (rs, rowNum) -> mapRow(rs);

    public AlertRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static AlertRecord mapRow(ResultSet rs) throws SQLException {
        Timestamp acked = rs.getTimestamp("acked_at");
        Long telemetryId = rs.getObject("telemetry_id") == null ? null : rs.getLong("telemetry_id");
        return new AlertRecord(
                rs.getLong("id"),
                rs.getString("device_id"),
                telemetryId,
                SourceType.valueOf(rs.getString("source_type")),
                AlertType.valueOf(rs.getString("alert_type")),
                AlertSeverity.valueOf(rs.getString("severity")),
                rs.getBigDecimal("measured_value"),
                rs.getBigDecimal("threshold_value"),
                rs.getString("message"),
                AlertStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("created_at").toInstant(),
                acked == null ? null : acked.toInstant()
        );
    }

    public AlertRecord insert(AlertRecord a) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    """
                    INSERT INTO alerts (
                        device_id, telemetry_id, source_type, alert_type, severity,
                        measured_value, threshold_value, message, status, created_at, acked_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, a.deviceId());
            if (a.telemetryId() != null) {
                ps.setLong(2, a.telemetryId());
            } else {
                ps.setNull(2, Types.BIGINT);
            }
            ps.setString(3, a.sourceType().name());
            ps.setString(4, a.alertType().name());
            ps.setString(5, a.severity().name());
            if (a.measuredValue() != null) {
                ps.setBigDecimal(6, a.measuredValue());
            } else {
                ps.setNull(6, Types.DECIMAL);
            }
            if (a.thresholdValue() != null) {
                ps.setBigDecimal(7, a.thresholdValue());
            } else {
                ps.setNull(7, Types.DECIMAL);
            }
            ps.setString(8, a.message());
            ps.setString(9, a.status().name());
            ps.setTimestamp(10, Timestamp.from(a.createdAt()));
            if (a.ackedAt() != null) {
                ps.setTimestamp(11, Timestamp.from(a.ackedAt()));
            } else {
                ps.setNull(11, Types.TIMESTAMP);
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long id = key != null ? key.longValue() : -1L;
        return new AlertRecord(
                id,
                a.deviceId(),
                a.telemetryId(),
                a.sourceType(),
                a.alertType(),
                a.severity(),
                a.measuredValue(),
                a.thresholdValue(),
                a.message(),
                a.status(),
                a.createdAt(),
                a.ackedAt()
        );
    }

    public boolean existsOpenByDeviceAndType(String deviceId, AlertType alertType) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alerts WHERE device_id = ? AND alert_type = ? AND status = 'OPEN'",
                Integer.class,
                deviceId, alertType.name()
        );
        return count != null && count > 0;
    }

    public long countOpenByDevice(String deviceId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alerts WHERE device_id = ? AND status = 'OPEN'",
                Long.class,
                deviceId
        );
        return count == null ? 0L : count;
    }

    public Map<String, Long> countOpenByAllDevices() {
        Map<String, Long> counts = new HashMap<>();
        jdbcTemplate.query(
                """
                SELECT device_id, COUNT(*) AS open_count
                FROM alerts
                WHERE status = 'OPEN'
                GROUP BY device_id
                """,
                rs -> {
                    counts.put(rs.getString("device_id"), rs.getLong("open_count"));
                }
        );
        return counts;
    }

    public List<AlertRecord> findAlerts(String deviceId, AlertStatus status, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM alerts WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (deviceId != null && !deviceId.isBlank()) {
            sql.append(" AND device_id = ?");
            params.add(deviceId);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            params.add(status.name());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        params.add(limit);
        return jdbcTemplate.query(sql.toString(), ROW_MAPPER, params.toArray());
    }

    public Optional<AlertRecord> findById(long alertId) {
        List<AlertRecord> rows = jdbcTemplate.query(
                "SELECT * FROM alerts WHERE id = ?",
                ROW_MAPPER,
                alertId
        );
        return rows.stream().findFirst();
    }

    public int ackAlert(long alertId, Instant ackedAt) {
        return jdbcTemplate.update(
                "UPDATE alerts SET status = 'ACKED', acked_at = ? WHERE id = ? AND status = 'OPEN'",
                Timestamp.from(ackedAt), alertId
        );
    }
}
