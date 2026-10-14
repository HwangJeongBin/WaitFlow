package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.ReservationIdempotency;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationIdempotencyRepository;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationIdempotencyService {

    static final int MAX_KEY_LENGTH = 100;

    private final ReservationIdempotencyRepository repository;

    public ReservationIdempotencyService(ReservationIdempotencyRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public ReservationCreationResult execute(
        String idempotencyKey,
        long slotId,
        long userId,
        Long waitlistId,
        Supplier<ReservationResponse> reservationCreator
    ) {
        if (idempotencyKey == null) {
            return ReservationCreationResult.created(reservationCreator.get());
        }
        validate(idempotencyKey);

        repository.insertIfAbsent(idempotencyKey, slotId, userId, waitlistId);
        ReservationIdempotency request = repository.findByIdForUpdate(idempotencyKey)
            .orElseThrow(() -> new IllegalStateException("Idempotency request was not created"));

        if (!request.matches(slotId, userId, waitlistId)) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }
        if (request.isCompleted()) {
            return ReservationCreationResult.replayed(request.toResponse());
        }

        ReservationResponse response = reservationCreator.get();
        request.complete(response.reservationId());
        repository.save(request);
        return ReservationCreationResult.created(response);
    }

    private void validate(String idempotencyKey) {
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_IDEMPOTENCY_KEY);
        }
    }
}
