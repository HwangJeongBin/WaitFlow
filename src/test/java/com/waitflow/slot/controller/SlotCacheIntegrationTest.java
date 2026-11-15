package com.waitflow.slot.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationRescheduleRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.slot.dto.SlotResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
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
        "spring.data.redis.connect-timeout=5s",
        "spring.data.redis.timeout=2s"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class SlotCacheIntegrationTest {

    private static final String SLOT_KEY = "slot:1";
    private static final String TARGET_SLOT_KEY = "slot:2";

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
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void clearCache() {
        redisTemplate.delete(List.of(SLOT_KEY, TARGET_SLOT_KEY));
    }

    @Test
    void servesRepeatedSlotLookupFromRedis() {
        SlotResponse first = getSlot();
        assertThat(first.remainingCapacity()).isEqualTo(1);
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isTrue();
        assertThat(redisTemplate.getExpire(SLOT_KEY)).isBetween(1L, 300L);

        jdbcTemplate.update("UPDATE slots SET reserved_count = 1 WHERE id = 1");

        SlotResponse cached = getSlot();
        assertThat(cached.remainingCapacity()).isEqualTo(1);

        redisTemplate.delete(SLOT_KEY);
        SlotResponse refreshed = getSlot();
        assertThat(refreshed.remainingCapacity()).isZero();
    }

    @Test
    void recordsCacheHitMissAndWriteMetrics() {
        double missesBefore = timerCount("get", "miss");
        double hitsBefore = timerCount("get", "hit");
        double writesBefore = timerCount("put", "success");

        getSlot();
        getSlot();

        ResponseEntity<String> prometheus = restTemplate.getForEntity(
            "/actuator/prometheus",
            String.class
        );

        assertThat(timerCount("get", "miss")).isEqualTo(missesBefore + 1);
        assertThat(timerCount("get", "hit")).isEqualTo(hitsBefore + 1);
        assertThat(timerCount("put", "success")).isEqualTo(writesBefore + 1);
        assertThat(prometheus.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(prometheus.getBody())
            .contains("waitflow_slot_cache_operation_seconds_count")
            .contains("operation=\"get\"")
            .contains("outcome=\"hit\"")
            .contains("outcome=\"miss\"");
    }

    @Test
    void invalidatesSlotCacheAfterReservationAndCancellation() {
        getSlot();
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isTrue();

        ResponseEntity<ReservationResponse> created = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(1L)),
            ReservationResponse.class
        );

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isFalse();
        assertThat(getSlot().remainingCapacity()).isZero();
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isTrue();

        ResponseEntity<Void> canceled = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            created.getBody().reservationId()
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isFalse();
        assertThat(getSlot().remainingCapacity()).isEqualTo(1);
    }

    @Test
    void invalidatesSourceAndTargetCachesAfterReschedule() {
        getSlot(1L);
        getSlot(2L);
        ResponseEntity<ReservationResponse> created = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(1L)),
            ReservationResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();

        getSlot(1L);
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isTrue();
        assertThat(redisTemplate.hasKey(TARGET_SLOT_KEY)).isTrue();

        ResponseEntity<ReservationResponse> rescheduled = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}/slot",
            HttpMethod.PATCH,
            userEntity(1L, new ReservationRescheduleRequest(2L)),
            ReservationResponse.class,
            created.getBody().reservationId()
        );

        assertThat(rescheduled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(redisTemplate.hasKey(SLOT_KEY)).isFalse();
        assertThat(redisTemplate.hasKey(TARGET_SLOT_KEY)).isFalse();
        assertThat(getSlot(1L).remainingCapacity()).isEqualTo(1);
        assertThat(getSlot(2L).remainingCapacity()).isEqualTo(1);
    }

    private SlotResponse getSlot() {
        return getSlot(1L);
    }

    private SlotResponse getSlot(long slotId) {
        ResponseEntity<SlotResponse> response = restTemplate.getForEntity(
            "/api/v1/slots/{slotId}",
            SlotResponse.class,
            slotId
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private double timerCount(String operation, String outcome) {
        Timer timer = meterRegistry.find("waitflow.slot.cache.operation")
            .tags("operation", operation, "outcome", outcome)
            .timer();
        return timer == null ? 0 : timer.count();
    }
}
