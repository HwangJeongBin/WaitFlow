package com.waitflow.reservation.service;

import com.waitflow.reservation.dto.ReservationResponse;

record ReservationCreationResult(ReservationResponse response, boolean created) {

    static ReservationCreationResult created(ReservationResponse response) {
        return new ReservationCreationResult(response, true);
    }

    static ReservationCreationResult replayed(ReservationResponse response) {
        return new ReservationCreationResult(response, false);
    }
}
