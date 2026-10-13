package com.waitflow.waitlist.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;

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
}

