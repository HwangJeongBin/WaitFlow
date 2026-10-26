package com.waitflow.slot.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.repository.SlotRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class SlotService {

    private final SlotRepository slotRepository;
    private final SlotCache slotCache;

    public SlotService(SlotRepository slotRepository, SlotCache slotCache) {
        this.slotRepository = slotRepository;
        this.slotCache = slotCache;
    }

    public SlotResponse getSlot(long slotId) {
        return slotCache.get(slotId).orElseGet(() -> loadSlot(slotId));
    }

    public List<SlotResponse> getSlots() {
        return slotRepository.findAllByOrderByStartAtAsc()
            .stream()
            .map(SlotResponse::from)
            .toList();
    }

    private SlotResponse loadSlot(long slotId) {
        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        SlotResponse response = SlotResponse.from(slot);
        slotCache.put(response);
        return response;
    }
}

