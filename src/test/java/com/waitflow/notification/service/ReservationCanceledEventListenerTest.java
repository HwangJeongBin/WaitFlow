package com.waitflow.notification.service;

import static org.assertj.core.api.Assertions.assertThatCode;

import com.waitflow.reservation.event.ReservationCanceledEvent;
import org.junit.jupiter.api.Test;

class ReservationCanceledEventListenerTest {

    @Test
    void containsNotificationFailureAfterReservationCommit() {
        NotificationService notificationService = new NotificationService(null) {
            @Override
            public void notifyWaitingUsers(long slotId) {
                throw new RuntimeException("simulated notification failure");
            }
        };
        ReservationCanceledEventListener listener =
            new ReservationCanceledEventListener(notificationService);

        assertThatCode(() -> listener.handle(new ReservationCanceledEvent(1L)))
            .doesNotThrowAnyException();
    }
}
