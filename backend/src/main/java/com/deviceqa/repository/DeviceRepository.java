package com.deviceqa.repository;

import com.deviceqa.model.Device;
import com.deviceqa.model.SourceType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class DeviceRepository {
    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<Device> ROW_MAPPER = (rs, rowNum) -> mapRow(rs);

    public DeviceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static Device mapRow(ResultSet rs) throws SQLException {
        Timestamp lastSeen = rs.getTimestamp("last_seen_at");
        return new Device(
                rs.getString("device_id"),
                rs.getString("device_name"),
                rs.getString("model"),
                SourceType.valueOf(rs.getString("source_type")),
                rs.getString("firmware_version"),
                rs.getBigDecimal("temp_min"),
                rs.getBigDecimal("temp_max"),
                rs.getBigDecimal("hum_min"),
                rs.getBigDecimal("hum_max"),
                rs.getInt("heartbeat_timeout_sec"),
                lastSeen == null ? null : lastSeen.toInstant(),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()
        );
    }

    public void insert(Device d) {
        jdbcTemplate.update(
                """
                INSERT INTO devices (
                    device_id, device_name, model, source_type, firmware_version,
                    temp_min, temp_max, hum_min, hum_max, heartbeat_timeout_sec,
                    last_seen_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                d.deviceId(),
                d.deviceName(),
                d.model(),
                d.sourceType().name(),
                d.firmwareVersion(),
                d.tempMin(),
                d.tempMax(),
                d.humMin(),
                d.humMax(),
                d.heartbeatTimeoutSec(),
                d.lastSeenAt() == null ? null : Timestamp.from(d.lastSeenAt()),
                Timestamp.from(d.createdAt()),
                Timestamp.from(d.updatedAt())
        );
    }

    public Optional<Device> findById(String deviceId) {
        List<Device> rows = jdbcTemplate.query(
                "SELECT * FROM devices WHERE device_id = ?",
                ROW_MAPPER,
                deviceId
        );
        return rows.stream().findFirst();
    }

    public Optional<Device> lockById(String deviceId) {
        return jdbcTemplate.query("SELECT * FROM devices WHERE device_id = ? FOR UPDATE",
                ROW_MAPPER, deviceId).stream().findFirst();
    }

    public List<Device> findAll() {
        return jdbcTemplate.query("SELECT * FROM devices ORDER BY device_id ASC", ROW_MAPPER);
    }

    public int updateThresholds(
            String deviceId,
            BigDecimal tempMin,
            BigDecimal tempMax,
            BigDecimal humMin,
            BigDecimal humMax,
            int heartbeatTimeoutSec,
            Instant updatedAt
    ) {
        return jdbcTemplate.update(
                """
                UPDATE devices
                SET temp_min = ?, temp_max = ?, hum_min = ?, hum_max = ?,
                    heartbeat_timeout_sec = ?, updated_at = ?
                WHERE device_id = ?
                """,
                tempMin, tempMax, humMin, humMax, heartbeatTimeoutSec, Timestamp.from(updatedAt), deviceId
        );
    }

    public void updateLastSeen(String deviceId, Instant lastSeenAt) {
        Timestamp ts = Timestamp.from(lastSeenAt);
        jdbcTemplate.update(
                "UPDATE devices SET last_seen_at = ?, updated_at = ? WHERE device_id = ?",
                ts, ts, deviceId
        );
    }
}
