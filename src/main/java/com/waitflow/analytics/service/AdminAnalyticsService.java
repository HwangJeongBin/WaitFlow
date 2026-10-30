package com.waitflow.analytics.service;

import com.waitflow.analytics.dto.AdminAnalyticsResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotAnalyticsProjection;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.repository.WaitlistAnalyticsProjection;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminAnalyticsService {

    private final SlotRepository slotRepository;
    private final ReservationRepository reservationRepository;
    private final WaitlistRepository waitlistRepository;

    public AdminAnalyticsService(
        SlotRepository slotRepository,
        ReservationRepository reservationRepository,
        WaitlistRepository waitlistRepository
    ) {
        this.slotRepository = slotRepository;
        this.reservationRepository = reservationRepository;
        this.waitlistRepository = waitlistRepository;
    }

    @Transactional(readOnly = true)
    public AdminAnalyticsResponse getSummary() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        SlotAnalyticsProjection slots = slotRepository.summarizeUpcoming(now);
        WaitlistAnalyticsProjection waitlists = waitlistRepository.summarizeStatuses();
        long converted = waitlists.getConvertedWaitlists();
        long canceled = waitlists.getCanceledWaitlists();
        long resolved = converted + canceled;

        return new AdminAnalyticsResponse(
            now,
            slots.getUpcomingSlots(),
            slots.getOpenSlots(),
            slots.getTotalCapacity(),
            slots.getReservedSeats(),
            percentage(slots.getReservedSeats(), slots.getTotalCapacity()),
            reservationRepository.countUpcomingActive(now),
            waitlists.getActiveWaitlists(),
            waitlists.getNotifiedWaitlists(),
            converted,
            canceled,
            resolved,
            percentage(converted, resolved)
        );
    }

    private double percentage(long numerator, long denominator) {
        if (denominator == 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(numerator)
            .multiply(BigDecimal.valueOf(100))
            .divide(BigDecimal.valueOf(denominator), 1, RoundingMode.HALF_UP)
            .doubleValue();
    }
}
