package com.waitflow.incident.dlqreplay;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DependencyHealthWindowTest {

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private Instant now = START;
    private final DependencyHealthWindow window = new DependencyHealthWindow(
        Duration.ofMinutes(5), Duration.ofMinutes(2), () -> now
    );

    @Test
    void opensOnlyAfterStayingHealthyForTheWholeWindow() {
        healthyFor(4);
        assertThat(window.satisfiedSince()).isNull();
        healthyFor(1);
        assertThat(window.satisfiedSince()).isEqualTo(START);
    }

    @Test
    void oneFailureRestartsTheWindow() {
        healthyFor(5);
        window.unhealthy();
        assertThat(window.satisfiedSince()).isNull();
        healthyFor(4);
        assertThat(window.satisfiedSince()).isNull();
    }

    @Test
    void doesNotAssumeHealthDuringAnUnobservedGap() {
        window.healthy();
        now = now.plus(Duration.ofMinutes(10));
        window.healthy();
        assertThat(window.satisfiedSince()).isNull();
    }

    private void healthyFor(int minutes) {
        window.healthy();
        for (int minute = 0; minute < minutes; minute++) {
            now = now.plus(Duration.ofMinutes(1));
            window.healthy();
        }
    }
}
