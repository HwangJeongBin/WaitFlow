package com.waitflow.notification.service;

import static org.assertj.core.api.Assertions.assertThatCode;

import com.waitflow.reservation.event.ReservationCanceledEvent;
import org.junit.jupiter.api.Test;

class ReservationCanceledEventListenerTest {

    @Test
    void containsNotificationFailureAfterReservationCommit() {
        VacancyNotificationDispatcher notificationDispatcher = message -> {
            throw new RuntimeException("simulated notification failure");
        };
        ReservationCanceledEventListener listener =
            new ReservationCanceledEventListener(notificationDispatcher);

        assertThatCode(() -> listener.handle(ReservationCanceledEvent.create(1L)))
            .doesNotThrowAnyException();
    }
}
