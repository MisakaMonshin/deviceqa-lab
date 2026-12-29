package com.deviceqa.service;

import com.deviceqa.dto.TelemetryIngestRequest;
import com.deviceqa.dto.TelemetryIngestResponse;
import com.deviceqa.exception.BusinessValidationException;
import com.deviceqa.exception.DeviceNotFoundException;
import com.deviceqa.exception.DuplicateTelemetryException;
import com.deviceqa.model.TelemetryRecord;
import com.deviceqa.repository.DeviceRepository;
import com.deviceqa.repository.TelemetryRepository;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class TelemetryService {
    private final TelemetryTxHelper txHelper;
    private final DeviceRepository deviceRepository;
    private final TelemetryRepository telemetryRepository;

    public TelemetryService(
            TelemetryTxHelper txHelper,
            DeviceRepository deviceRepository,
            TelemetryRepository telemetryRepository
    ) {
        this.txHelper = txHelper;
        this.deviceRepository = deviceRepository;
        this.telemetryRepository = telemetryRepository;
    }

    /**
     * 非事务外层入口：撞唯一约束时，内层事务已回滚，再安全查询既有 ID 并返回 409。
     */
    public TelemetryIngestResponse ingest(TelemetryIngestRequest req) {
        try {
            return txHelper.ingestTx(req);
        } catch (DuplicateKeyException ex) {
            Long existingId = telemetryRepository.findIdByDeviceAndSeq(req.deviceId(), req.seqNo()).orElse(null);
            throw new DuplicateTelemetryException(req.deviceId(), req.seqNo(), existingId);
        }
    }

    public List<TelemetryRecord> getHistory(String deviceId, int limit) {
        if (limit < 1 || limit > 500) {
            throw new BusinessValidationException("INVALID_LIMIT", "limit 必须在 [1, 500] 之间");
        }
        deviceRepository.findById(deviceId).orElseThrow(() -> new DeviceNotFoundException(deviceId));
        return telemetryRepository.findHistory(deviceId, limit);
    }
}
