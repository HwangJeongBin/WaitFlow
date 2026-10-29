package com.waitflow.slot.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class SlotTest {

    private static final OffsetDateTime START_AT =
        OffsetDateTime.of(2026, 10, 25, 19, 0, 0, 0, ZoneOffset.ofHours(9));
    private static final OffsetDateTime END_AT = START_AT.plusHours(1);

    @Test
    void reservesWithinCapacity() {
        Slot slot = Slot.create("Premium Wash", START_AT, END_AT, 2);

        slot.reserve();

        assertThat(slot.getReservedCount()).isEqualTo(1);
        assertThat(slot.getRemainingCapacity()).isEqualTo(1);
        assertThat(slot.isAvailable()).isTrue();
    }

    @Test
    void rejectsReservationWhenFull() {
        Slot slot = Slot.create("Premium Wash", START_AT, END_AT, 1);
        slot.reserve();

        assertThatIllegalStateException().isThrownBy(slot::reserve);
        assertThat(slot.getReservedCount()).isEqualTo(1);
    }

    @Test
    void cancelsReservationWithoutDroppingBelowZero() {
        Slot slot = Slot.create("Premium Wash", START_AT, END_AT, 1);
        slot.reserve();

        slot.cancelReservation();

        assertThat(slot.getReservedCount()).isZero();
        assertThatIllegalStateException().isThrownBy(slot::cancelReservation);
    }

    @Test
    void rejectsInvalidTimeRange() {
        assertThatIllegalArgumentException().isThrownBy(() ->
            Slot.create("Premium Wash", END_AT, START_AT, 1)
        );
    }

    @Test
    void rejectsNonPositiveCapacity() {
        assertThatIllegalArgumentException().isThrownBy(() ->
            Slot.create("Premium Wash", START_AT, END_AT, 0)
        );
    }

    @Test
    void closesAndReopensSlotAvailability() {
        Slot slot = Slot.create("Premium Wash", START_AT, END_AT, 2);

        slot.changeStatus(SlotStatus.CLOSED);
        assertThat(slot.isAvailable()).isFalse();

        slot.changeStatus(SlotStatus.OPEN);
        assertThat(slot.isAvailable()).isTrue();
    }

    @Test
    void rejectsCapacityBelowReservedCount() {
        Slot slot = Slot.create("Premium Wash", START_AT, END_AT, 3);
        slot.reserve();
        slot.reserve();

        assertThatIllegalStateException().isThrownBy(() -> slot.updateCapacity(1));
        assertThat(slot.getCapacity()).isEqualTo(3);
    }
}

