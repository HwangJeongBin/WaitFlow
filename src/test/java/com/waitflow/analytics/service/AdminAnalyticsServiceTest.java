package com.waitflow.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.waitflow.analytics.dto.AdminAnalyticsResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotAnalyticsProjection;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.repository.WaitlistAnalyticsProjection;
import com.waitflow.waitlist.repository.WaitlistRepository;
import org.junit.jupiter.api.Test;

class AdminAnalyticsServiceTest {

    @Test
    void calculatesOccupancyAndResolvedWaitlistConversionRates() {
        SlotRepository slotRepository = mock(SlotRepository.class);
        ReservationRepository reservationRepository = mock(ReservationRepository.class);
        WaitlistRepository waitlistRepository = mock(WaitlistRepository.class);
        SlotAnalyticsProjection slots = mock(SlotAnalyticsProjection.class);
        WaitlistAnalyticsProjection waitlists = mock(WaitlistAnalyticsProjection.class);
        when(slots.getUpcomingSlots()).thenReturn(8L);
        when(slots.getOpenSlots()).thenReturn(6L);
        when(slots.getTotalCapacity()).thenReturn(20L);
        when(slots.getReservedSeats()).thenReturn(9L);
        when(slotRepository.summarizeUpcoming(any())).thenReturn(slots);
        when(reservationRepository.countUpcomingActive(any())).thenReturn(9L);
        when(waitlists.getActiveWaitlists()).thenReturn(7L);
        when(waitlists.getNotifiedWaitlists()).thenReturn(2L);
        when(waitlists.getConvertedWaitlists()).thenReturn(6L);
        when(waitlists.getCanceledWaitlists()).thenReturn(2L);
        when(waitlistRepository.summarizeStatuses()).thenReturn(waitlists);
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
        WaitlistAnalyticsProjection waitlists = mock(WaitlistAnalyticsProjection.class);
        when(slotRepository.summarizeUpcoming(any())).thenReturn(slots);
        when(waitlistRepository.summarizeStatuses()).thenReturn(waitlists);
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
