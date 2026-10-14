package com.waitflow.waitlist.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import java.time.OffsetDateTime;

class WaitlistTest {

    @Test
    void createsWaitingEntry() {
        Waitlist waitlist = Waitlist.create(10L, 20L);

        assertThat(waitlist.getUserId()).isEqualTo(10L);
        assertThat(waitlist.getSlotId()).isEqualTo(20L);
        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(waitlist.getNotifiedAt()).isNull();
    }

    @Test
    void transitionsFromWaitingToNotifiedToReserved() {
        Waitlist waitlist = Waitlist.create(10L, 20L);

        waitlist.markNotified();

        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(waitlist.getNotifiedAt()).isNotNull();

        waitlist.markReserved();

        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.RESERVED);
    }

    @Test
    void cancelsWaitingEntry() {
        Waitlist waitlist = Waitlist.create(10L, 20L);

        waitlist.cancel();

        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.CANCELED);
    }

    @Test
    void cancelsNotifiedEntryWithoutRemovingNotificationTime() {
        Waitlist waitlist = Waitlist.create(10L, 20L);
        waitlist.markNotified();

        waitlist.cancel();

        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.CANCELED);
        assertThat(waitlist.getNotifiedAt()).isNotNull();
    }

    @Test
    void rejectsInvalidStateTransitions() {
        Waitlist waiting = Waitlist.create(10L, 20L);
        assertThatIllegalStateException().isThrownBy(waiting::markReserved);

        Waitlist reserved = Waitlist.create(11L, 20L);
        reserved.markNotified();
        reserved.markReserved();
        assertThatIllegalStateException().isThrownBy(reserved::cancel);
        assertThatIllegalStateException().isThrownBy(reserved::markNotified);
    }

    @Test
    void createsConditionEntryAndRecordsMatchedSlot() {
        OffsetDateTime availableFrom = OffsetDateTime.parse("2026-10-25T18:00:00+09:00");
        OffsetDateTime availableUntil = OffsetDateTime.parse("2026-10-25T21:00:00+09:00");
        Waitlist waitlist = Waitlist.createCondition(
            10L,
            "Premium Wash",
            availableFrom,
            availableUntil
        );

        waitlist.markNotified(20L);

        assertThat(waitlist.getType()).isEqualTo(WaitlistType.CONDITION);
        assertThat(waitlist.getSlotId()).isNull();
        assertThat(waitlist.getMatchedSlotId()).isEqualTo(20L);
        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void requeuesNotifiedEntryForTheNextVacancy() {
        Waitlist waitlist = Waitlist.create(10L, 20L);
        waitlist.markNotified();

        waitlist.requeue();

        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(waitlist.getMatchedSlotId()).isNull();
        assertThat(waitlist.getNotifiedAt()).isNull();
    }
}

