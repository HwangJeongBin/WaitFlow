package com.waitflow.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.signIn;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.reservation.service.OptimisticLockRetryMetrics;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.reservation.atomic-update-enabled=false",
        "waitflow.reservation.optimistic-lock-enabled=true",
        "waitflow.reservation.pessimistic-lock-enabled=false"
    }
)
@Sql(statements = {
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0, version = 0 WHERE id = 1"
})
class OptimisticLockReservationConcurrencyExperiment {

    private static final int REQUEST_COUNT = 100;
    private static final long SLOT_ID = 1L;
    private static final long FIRST_USER_ID = 3_001L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OptimisticLockRetryMetrics retryMetrics;

    @BeforeEach
    void prepareExperiment() {
        retryMetrics.reset();
        jdbcTemplate.update("""
            INSERT INTO users (id, name)
            SELECT id, 'Optimistic Lock User ' || id
            FROM generate_series(?, ?) AS id
            ON CONFLICT (id) DO NOTHING
            """, FIRST_USER_ID, FIRST_USER_ID + REQUEST_COUNT - 1);
        signIn(
            restTemplate,
            LongStream.range(FIRST_USER_ID, FIRST_USER_ID + REQUEST_COUNT).toArray()
        );
    }

    @Test
    void preventsOverbookingWithOptimisticLockAndRetry() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(REQUEST_COUNT);
        CountDownLatch ready = new CountDownLatch(REQUEST_COUNT);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpStatus>> responses = new ArrayList<>();

        try {
            for (int index = 0; index < REQUEST_COUNT; index++) {
                long userId = FIRST_USER_ID + index;
                responses.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent start timed out");
                    }
                    ResponseEntity<Void> response = restTemplate.exchange(
                        "/api/v1/slots/{slotId}/reservations",
                        HttpMethod.POST,
                        userEntity(userId, new ReservationCreateRequest(null)),
                        Void.class,
                        SLOT_ID
                    );
                    return HttpStatus.valueOf(response.getStatusCode().value());
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            long startedAt = System.nanoTime();
            start.countDown();

            List<HttpStatus> statuses = new ArrayList<>();
            for (Future<HttpStatus> response : responses) {
                statuses.add(response.get(30, TimeUnit.SECONDS));
            }
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

            long createdCount = statuses.stream()
                .filter(HttpStatus.CREATED::equals)
                .count();
            long conflictCount = statuses.stream()
                .filter(HttpStatus.CONFLICT::equals)
                .count();
            long activeReservationCount = reservationRepository.countBySlotIdAndStatus(
                SLOT_ID,
                ReservationStatus.RESERVED
            );
            Slot slot = slotRepository.findById(SLOT_ID).orElseThrow();
            long retryCount = retryMetrics.getRetryCount();

            System.out.printf(
                "OPTIMISTIC_LOCK_RESULT requests=%d created=%d conflicts=%d retries=%d "
                    + "activeReservations=%d reservedCount=%d capacity=%d elapsedMs=%d%n",
                REQUEST_COUNT,
                createdCount,
                conflictCount,
                retryCount,
                activeReservationCount,
                slot.getReservedCount(),
                slot.getCapacity(),
                elapsed.toMillis()
            );

            assertThat(statuses).allMatch(
                status -> status == HttpStatus.CREATED || status == HttpStatus.CONFLICT
            );
            assertThat(createdCount).isEqualTo(1);
            assertThat(conflictCount).isEqualTo(REQUEST_COUNT - 1);
            assertThat(activeReservationCount).isEqualTo(1);
            assertThat(slot.getReservedCount()).isEqualTo(1);
            assertThat(activeReservationCount).isEqualTo(slot.getReservedCount());
        } finally {
            executor.shutdownNow();
        }
    }
}
