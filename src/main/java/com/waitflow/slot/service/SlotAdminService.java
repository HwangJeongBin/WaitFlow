package com.waitflow.slot.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.dto.SlotCapacityUpdateRequest;
import com.waitflow.slot.dto.SlotCreateRequest;
import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.dto.SlotStatusUpdateRequest;
import com.waitflow.slot.repository.SlotRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SlotAdminService {

    private final SlotRepository slotRepository;
    private final SlotCache slotCache;

    public SlotAdminService(SlotRepository slotRepository, SlotCache slotCache) {
        this.slotRepository = slotRepository;
        this.slotCache = slotCache;
    }

    @Transactional
    public SlotResponse create(SlotCreateRequest request) {
        String serviceName = request.serviceName().trim();
        if (slotRepository.existsByServiceNameIgnoreCaseAndStartAt(
            serviceName,
            request.startAt()
        )) {
            throw new BusinessException(ErrorCode.SLOT_ALREADY_EXISTS);
        }

        try {
            Slot slot = Slot.create(
                serviceName,
                request.startAt(),
                request.endAt(),
                request.capacity()
            );
            return SlotResponse.from(slotRepository.saveAndFlush(slot));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.SLOT_ALREADY_EXISTS);
        }
    }

    @Transactional
    public SlotResponse updateCapacity(long slotId, SlotCapacityUpdateRequest request) {
        Slot slot = getSlot(slotId);
        try {
            slot.updateCapacity(request.capacity());
        } catch (IllegalStateException exception) {
            throw new BusinessException(ErrorCode.SLOT_CAPACITY_BELOW_RESERVED);
        }
        slotCache.evict(slotId);
        return SlotResponse.from(slot);
    }

    @Transactional
    public SlotResponse updateStatus(long slotId, SlotStatusUpdateRequest request) {
        Slot slot = getSlot(slotId);
        slot.changeStatus(request.status());
        slotCache.evict(slotId);
        return SlotResponse.from(slot);
    }

    private Slot getSlot(long slotId) {
        return slotRepository.findByIdForUpdate(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }
}

