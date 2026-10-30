package com.waitflow.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.waitflow.analytics.dto.AdminAnalyticsResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotAnalyticsProjection;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import org.junit.jupiter.api.Test;

class AdminAnalyticsServiceTest {

    @Test
    void calculatesOccupancyAndResolvedWaitlistConversionRates() {
        SlotRepository slotRepository = mock(SlotRepository.class);
        ReservationRepository reservationRepository = mock(ReservationRepository.class);
        WaitlistRepository waitlistRepository = mock(WaitlistRepository.class);
        SlotAnalyticsProjection slots = mock(SlotAnalyticsProjection.class);
        when(slots.getUpcomingSlots()).thenReturn(8L);
        when(slots.getOpenSlots()).thenReturn(6L);
        when(slots.getTotalCapacity()).thenReturn(20L);
        when(slots.getReservedSeats()).thenReturn(9L);
        when(slotRepository.summarizeUpcoming(any())).thenReturn(slots);
        when(reservationRepository.countUpcomingActive(any())).thenReturn(9L);
        when(waitlistRepository.countByStatusIn(any())).thenReturn(7L);
        when(waitlistRepository.countByStatus(WaitlistStatus.NOTIFIED)).thenReturn(2L);
        when(waitlistRepository.countByStatus(WaitlistStatus.RESERVED)).thenReturn(6L);
        when(waitlistRepository.countByStatus(WaitlistStatus.CANCELED)).thenReturn(2L);
        AdminAnalyticsService service = new AdminAnalyticsService(
            slotRepository,
            reservationRepository,
            waitlistRepository
        );

        AdminAnalyticsResponse response = service.getSummary();

        assertThat(response.upcomingSlots()).isEqualTo(8);
        assertThat(response.openSlots()).isEqualTo(6);
        assertThat(response.occupancyRate()).isEqualTo(45.0);
        assertThat(response.activeReservations()).isEqualTo(9);
        assertThat(response.activeWaitlists()).isEqualTo(7);
        assertThat(response.notifiedWaitlists()).isEqualTo(2);
        assertThat(response.resolvedWaitlists()).isEqualTo(8);
        assertThat(response.waitlistConversionRate()).isEqualTo(75.0);
    }

    @Test
    void returnsZeroRatesWhenThereIsNoCapacityOrResolvedWaitlist() {
        SlotRepository slotRepository = mock(SlotRepository.class);
        ReservationRepository reservationRepository = mock(ReservationRepository.class);
        WaitlistRepository waitlistRepository = mock(WaitlistRepository.class);
        SlotAnalyticsProjection slots = mock(SlotAnalyticsProjection.class);
        when(slotRepository.summarizeUpcoming(any())).thenReturn(slots);
        AdminAnalyticsService service = new AdminAnalyticsService(
            slotRepository,
            reservationRepository,
            waitlistRepository
        );

        AdminAnalyticsResponse response = service.getSummary();

        assertThat(response.occupancyRate()).isZero();
        assertThat(response.waitlistConversionRate()).isZero();
    }
}
