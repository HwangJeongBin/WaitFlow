package com.waitflow.slot.service;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.service.AdminAuditService;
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
    private final AdminAuditService adminAuditService;

    public SlotAdminService(
        SlotRepository slotRepository,
        SlotCache slotCache,
        AdminAuditService adminAuditService
    ) {
        this.slotRepository = slotRepository;
        this.slotCache = slotCache;
        this.adminAuditService = adminAuditService;
    }

    @Transactional
    public SlotResponse create(SlotCreateRequest request, String actorUsername) {
        String serviceName = request.serviceName().trim();
        if (slotRepository.existsByServiceNameIgnoreCaseAndStartAt(
            serviceName,
            request.startAt()
        )) {
            throw new BusinessException(ErrorCode.SLOT_ALREADY_EXISTS);
        }

        try {
            Slot slot = slotRepository.saveAndFlush(Slot.create(
                serviceName,
                request.startAt(),
                request.endAt(),
                request.capacity()
            ));
            adminAuditService.record(
                actorUsername,
                AdminAuditAction.SLOT_CREATED,
                "SLOT",
                slot.getId(),
                serviceName + " 일정 생성 (정원 " + slot.getCapacity() + ")"
            );
            return SlotResponse.from(slot);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.SLOT_ALREADY_EXISTS);
        }
    }

    @Transactional
    public SlotResponse updateCapacity(
        long slotId,
        SlotCapacityUpdateRequest request,
        String actorUsername
    ) {
        Slot slot = getSlot(slotId);
        int previousCapacity = slot.getCapacity();
        try {
            slot.updateCapacity(request.capacity());
        } catch (IllegalStateException exception) {
            throw new BusinessException(ErrorCode.SLOT_CAPACITY_BELOW_RESERVED);
        }
        adminAuditService.record(
            actorUsername,
            AdminAuditAction.SLOT_CAPACITY_UPDATED,
            "SLOT",
            slotId,
            "정원 " + previousCapacity + " → " + slot.getCapacity()
        );
        slotCache.evict(slotId);
        return SlotResponse.from(slot);
    }

    @Transactional
    public SlotResponse updateStatus(
        long slotId,
        SlotStatusUpdateRequest request,
        String actorUsername
    ) {
        Slot slot = getSlot(slotId);
        var previousStatus = slot.getStatus();
        slot.changeStatus(request.status());
        adminAuditService.record(
            actorUsername,
            AdminAuditAction.SLOT_STATUS_UPDATED,
            "SLOT",
            slotId,
            "운영 상태 " + previousStatus + " → " + slot.getStatus()
        );
        slotCache.evict(slotId);
        return SlotResponse.from(slot);
    }

    private Slot getSlot(long slotId) {
        return slotRepository.findByIdForUpdate(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }
}

