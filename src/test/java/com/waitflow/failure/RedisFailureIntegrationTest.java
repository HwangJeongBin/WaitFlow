package com.waitflow.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationHoldCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.repository.SlotRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.cache.slot.enabled=true",
        "spring.data.redis.connect-timeout=500ms",
        "spring.data.redis.timeout=500ms"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0, version = 0 WHERE id = 1"
})
class RedisFailureIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> REDIS =
        new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void keepsCoreReservationsAvailableButFailsHoldClosedWhenRedisStops() {
        ResponseEntity<SlotResponse> warmed = restTemplate.getForEntity(
            "/api/v1/slots/1",
            SlotResponse.class
        );
        assertThat(warmed.getStatusCode()).isEqualTo(HttpStatus.OK);

        REDIS.stop();

        double fallbacksBefore = timerCount("get", "fallback");
        ResponseEntity<SlotResponse> fallback = restTemplate.getForEntity(
            "/api/v1/slots/1",
            SlotResponse.class
        );
        ResponseEntity<ReservationResponse> created = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(1L)),
            ReservationResponse.class
        );

        assertThat(fallback.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fallback.getBody()).isNotNull();
        assertThat(fallback.getBody().remainingCapacity()).isEqualTo(1);
        assertThat(timerCount("get", "fallback")).isEqualTo(fallbacksBefore + 1);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        assertInvariant(1);

        ResponseEntity<Void> canceled = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            created.getBody().reservationId()
        );
        ResponseEntity<ErrorResponse> hold = restTemplate.exchange(
            "/api/v1/slots/1/holds",
            HttpMethod.POST,
            userEntity(2L, new ReservationHoldCreateRequest(2L)),
            ErrorResponse.class
        );
        ResponseEntity<ErrorResponse> activeHold = restTemplate.exchange(
            "/api/v1/users/2/holds/active",
            HttpMethod.GET,
            userEntity(2L),
            ErrorResponse.class
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertInvariant(0);
        assertThat(hold.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(hold.getBody()).isNotNull();
        assertThat(hold.getBody().code()).isEqualTo("HOLD_SERVICE_UNAVAILABLE");
        assertThat(activeHold.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(activeHold.getBody()).isNotNull();
        assertThat(activeHold.getBody().code()).isEqualTo("HOLD_SERVICE_UNAVAILABLE");
    }

    private void assertInvariant(int expectedActiveReservations) {
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(expectedActiveReservations);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount())
            .isEqualTo(expectedActiveReservations);
    }

    private double timerCount(String operation, String outcome) {
        Timer timer = meterRegistry.find("waitflow.slot.cache.operation")
            .tags("operation", operation, "outcome", outcome)
            .timer();
        return timer == null ? 0 : timer.count();
    }
}
