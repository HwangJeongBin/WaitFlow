package com.waitflow.slot.service;

import com.waitflow.reservation.event.ReservationCanceledEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class SlotCacheInvalidationListener {

    private final SlotCache slotCache;

    public SlotCacheInvalidationListener(SlotCache slotCache) {
        this.slotCache = slotCache;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handle(ReservationCanceledEvent event) {
        slotCache.evict(event.slotId());
    }
}
