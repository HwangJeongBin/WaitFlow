package com.waitflow.reservation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;

class ReservationTest {

    @Test
    void createsReservedReservation() {
        Reservation reservation = Reservation.create(10L, 20L);

        assertThat(reservation.getUserId()).isEqualTo(10L);
        assertThat(reservation.getSlotId()).isEqualTo(20L);
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.RESERVED);
        assertThat(reservation.getCanceledAt()).isNull();
    }

    @Test
    void cancelsReservedReservation() {
        Reservation reservation = Reservation.create(10L, 20L);

        reservation.cancel();

        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.CANCELED);
        assertThat(reservation.getCanceledAt()).isNotNull();
    }

    @Test
    void doesNotRestoreOrCancelCanceledReservationAgain() {
        Reservation reservation = Reservation.create(10L, 20L);
        reservation.cancel();

        assertThatIllegalStateException().isThrownBy(reservation::cancel);
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.CANCELED);
    }

    @Test
    void reschedulesReservedReservation() {
        Reservation reservation = Reservation.create(10L, 20L);

        reservation.reschedule(30L);

        assertThat(reservation.getSlotId()).isEqualTo(30L);
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.RESERVED);
    }

    @Test
    void doesNotRescheduleCanceledReservation() {
        Reservation reservation = Reservation.create(10L, 20L);
        reservation.cancel();

        assertThatIllegalStateException().isThrownBy(() -> reservation.reschedule(30L));
        assertThat(reservation.getSlotId()).isEqualTo(20L);
    }
}

