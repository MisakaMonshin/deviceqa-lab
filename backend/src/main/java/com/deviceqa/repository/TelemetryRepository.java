package com.deviceqa.repository;

import com.deviceqa.model.SourceType;
import com.deviceqa.model.TelemetryRecord;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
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
public class TelemetryRepository {
    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<TelemetryRecord> ROW_MAPPER = (rs, rowNum) -> mapRow(rs);

    public TelemetryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static TelemetryRecord mapRow(ResultSet rs) throws SQLException {
        return new TelemetryRecord(
                rs.getLong("id"),
                rs.getString("device_id"),
                rs.getLong("seq_no"),
                SourceType.valueOf(rs.getString("source_type")),
                rs.getBigDecimal("temperature_c"),
                rs.getBigDecimal("humidity_pct"),
                (Integer) rs.getObject("battery_mv"),
                (Integer) rs.getObject("rssi_dbm"),
                rs.getString("raw_status"),
                rs.getTimestamp("sampled_at").toInstant(),
                rs.getTimestamp("received_at").toInstant()
        );
    }

    public TelemetryRecord insert(TelemetryRecord r) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    """
                    INSERT INTO telemetry_records (
                        device_id, seq_no, source_type, temperature_c, humidity_pct,
                        battery_mv, rssi_dbm, raw_status, sampled_at, received_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, r.deviceId());
            ps.setLong(2, r.seqNo());
            ps.setString(3, r.sourceType().name());
            if (r.temperatureC() != null) {
                ps.setBigDecimal(4, r.temperatureC());
            } else {
                ps.setNull(4, Types.DECIMAL);
            }
            if (r.humidityPct() != null) {
                ps.setBigDecimal(5, r.humidityPct());
            } else {
                ps.setNull(5, Types.DECIMAL);
            }
            if (r.batteryMv() != null) {
                ps.setInt(6, r.batteryMv());
            } else {
                ps.setNull(6, Types.INTEGER);
            }
            if (r.rssiDbm() != null) {
                ps.setInt(7, r.rssiDbm());
            } else {
                ps.setNull(7, Types.INTEGER);
            }
            ps.setString(8, r.rawStatus());
            ps.setTimestamp(9, Timestamp.from(r.sampledAt()));
            ps.setTimestamp(10, Timestamp.from(r.receivedAt()));
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        long id = key != null ? key.longValue() : -1L;
        return new TelemetryRecord(
                id,
                r.deviceId(),
                r.seqNo(),
                r.sourceType(),
                r.temperatureC(),
                r.humidityPct(),
                r.batteryMv(),
                r.rssiDbm(),
                r.rawStatus(),
                r.sampledAt(),
                r.receivedAt()
        );
    }

    public Optional<Long> findIdByDeviceAndSeq(String deviceId, long seqNo) {
        List<Long> rows = jdbcTemplate.query(
                "SELECT id FROM telemetry_records WHERE device_id = ? AND seq_no = ?",
                (rs, rowNum) -> rs.getLong("id"),
                deviceId, seqNo
        );
        return rows.stream().findFirst();
    }

    public Optional<TelemetryRecord> findLatestByDevice(String deviceId) {
        List<TelemetryRecord> rows = jdbcTemplate.query(
                "SELECT * FROM telemetry_records WHERE device_id = ? ORDER BY id DESC LIMIT 1",
                ROW_MAPPER,
                deviceId
        );
        return rows.stream().findFirst();
    }

    public Map<String, TelemetryRecord> findLatestByAllDevices() {
        List<TelemetryRecord> rows = jdbcTemplate.query(
                """
                SELECT t.*
                FROM telemetry_records t
                INNER JOIN (
                    SELECT device_id, MAX(id) AS max_id
                    FROM telemetry_records
                    GROUP BY device_id
                ) latest ON t.id = latest.max_id
                """,
                ROW_MAPPER
        );
        Map<String, TelemetryRecord> byDevice = new HashMap<>(Math.max(16, rows.size() * 2));
        for (TelemetryRecord record : rows) {
            byDevice.put(record.deviceId(), record);
        }
        return byDevice;
    }

    public List<TelemetryRecord> findHistory(String deviceId, int limit) {
        return jdbcTemplate.query(
                "SELECT * FROM telemetry_records WHERE device_id = ? ORDER BY received_at DESC, id DESC LIMIT ?",
                ROW_MAPPER,
                deviceId, limit
        );
    }
}
