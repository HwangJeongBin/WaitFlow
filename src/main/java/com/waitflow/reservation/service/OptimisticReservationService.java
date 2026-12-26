package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.dto.ReservationResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Service
public class OptimisticReservationService {

    private final OptimisticReservationAttemptService attemptService;
    private final OptimisticLockRetryMetrics retryMetrics;
    private final int maxAttempts;

    public OptimisticReservationService(
        OptimisticReservationAttemptService attemptService,
        OptimisticLockRetryMetrics retryMetrics,
        @Value("${waitflow.reservation.optimistic-max-attempts:3}") int maxAttempts
    ) {
        this.attemptService = attemptService;
        this.retryMetrics = retryMetrics;
        this.maxAttempts = maxAttempts;
    }

    public ReservationResponse create(long slotId, long userId) {
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return attemptService.create(slotId, userId);
            } catch (OptimisticLockingFailureException exception) {
                if (attempt == maxAttempts) {
                    throw new BusinessException(ErrorCode.SLOT_FULL);
                }
                retryMetrics.increment();
            }
        }
        throw new BusinessException(ErrorCode.SLOT_FULL);
    }
}
