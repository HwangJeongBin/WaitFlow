package com.waitflow.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.common.response.ErrorResponse;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.dto.ConditionalWaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistResponse;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Sql(statements = {
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0, version = 0 WHERE id = 1"
})
class CoreReservationJourneyE2ETest {

    private static final long SLOT_ID = 1L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Test
    void completesCancellationNotificationContentionAndRecoveryJourney() throws Exception {
        ReservationResponse initialReservation = reserve(10L, null).getBody();
        assertThat(initialReservation).isNotNull();

        WaitlistResponse slotWaitlist = registerSlotWaitlist(1L);
        WaitlistResponse conditionWaitlist = registerConditionWaitlist(2L);

        cancelReservation(initialReservation.reservationId());

        assertWaitlistStatus(slotWaitlist.waitlistId(), WaitlistStatus.NOTIFIED);
        assertWaitlistStatus(conditionWaitlist.waitlistId(), WaitlistStatus.NOTIFIED);

        List<ClaimAttempt> attempts = claimConcurrently(
            new ClaimRequest(1L, slotWaitlist.waitlistId()),
            new ClaimRequest(2L, conditionWaitlist.waitlistId())
        );

        assertThat(attempts)
            .extracting(attempt -> attempt.response().getStatusCode())
            .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);

        ClaimAttempt winner = attempts.stream()
            .filter(attempt -> attempt.response().getStatusCode() == HttpStatus.CREATED)
            .findFirst()
            .orElseThrow();
        ClaimAttempt loser = attempts.stream()
            .filter(attempt -> attempt.response().getStatusCode() == HttpStatus.CONFLICT)
            .findFirst()
            .orElseThrow();
        ErrorResponse loserError = objectMapper.readValue(
            loser.response().getBody(),
            ErrorResponse.class
        );
        // 진 쪽이 이긴 쪽의 커밋 뒤에 검사하면 대기가 이미 WAITING으로 돌아가 있다.
        assertThat(loserError.code()).isIn("SLOT_FULL", "WAITLIST_NOT_NOTIFIED");

        ReservationResponse winningReservation = objectMapper.readValue(
            winner.response().getBody(),
            ReservationResponse.class
        );
        assertWaitlistStatus(winner.waitlistId(), WaitlistStatus.RESERVED);
        assertWaitlistStatus(loser.waitlistId(), WaitlistStatus.WAITING);
        assertSlotInvariant();

        cancelReservation(winningReservation.reservationId());

        assertWaitlistStatus(loser.waitlistId(), WaitlistStatus.NOTIFIED);
        ReservationResponse recoveredReservation = reserve(
            loser.userId(),
            loser.waitlistId()
        ).getBody();

        assertThat(recoveredReservation).isNotNull();
        assertThat(recoveredReservation.userId()).isEqualTo(loser.userId());
        assertWaitlistStatus(loser.waitlistId(), WaitlistStatus.RESERVED);
        assertSlotInvariant();
        assertThat(reservationRepository.findById(initialReservation.reservationId()).orElseThrow()
            .getStatus()).isEqualTo(ReservationStatus.CANCELED);
        assertThat(reservationRepository.findById(winningReservation.reservationId()).orElseThrow()
            .getStatus()).isEqualTo(ReservationStatus.CANCELED);
    }

    private WaitlistResponse registerSlotWaitlist(long userId) {
        ResponseEntity<WaitlistResponse> response = restTemplate.exchange(
            "/api/v1/slots/{slotId}/waitlists",
            HttpMethod.POST,
            userEntity(userId, new WaitlistCreateRequest(userId)),
            WaitlistResponse.class,
            SLOT_ID
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private WaitlistResponse registerConditionWaitlist(long userId) {
        ConditionalWaitlistCreateRequest request = new ConditionalWaitlistCreateRequest(
            userId,
            "premium wash",
            OffsetDateTime.parse("2026-10-25T18:00:00+09:00"),
            OffsetDateTime.parse("2026-10-25T21:00:00+09:00")
        );
        ResponseEntity<WaitlistResponse> response = restTemplate.exchange(
            "/api/v1/waitlists/conditions",
            HttpMethod.POST,
            userEntity(userId, request),
            WaitlistResponse.class
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private List<ClaimAttempt> claimConcurrently(ClaimRequest first, ClaimRequest second)
        throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<ClaimAttempt> firstAttempt = executor.submit(
                () -> claimWhenReleased(first, ready, start)
            );
            Future<ClaimAttempt> secondAttempt = executor.submit(
                () -> claimWhenReleased(second, ready, start)
            );
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(
                firstAttempt.get(10, TimeUnit.SECONDS),
                secondAttempt.get(10, TimeUnit.SECONDS)
            );
        } finally {
            executor.shutdownNow();
        }
    }

    private ClaimAttempt claimWhenReleased(
        ClaimRequest request,
        CountDownLatch ready,
        CountDownLatch start
    ) throws InterruptedException {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        ResponseEntity<String> response = restTemplate.exchange(
            "/api/v1/slots/{slotId}/reservations",
            HttpMethod.POST,
            userEntity(
                request.userId(),
                new ReservationCreateRequest(request.userId(), request.waitlistId())
            ),
            String.class,
            SLOT_ID
        );
        return new ClaimAttempt(request.userId(), request.waitlistId(), response);
    }

    private ResponseEntity<ReservationResponse> reserve(long userId, Long waitlistId) {
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/reservations",
            HttpMethod.POST,
            userEntity(userId, new ReservationCreateRequest(userId, waitlistId)),
            ReservationResponse.class,
            SLOT_ID
        );
    }

    private void cancelReservation(long reservationId) {
        long userId = reservationRepository.findById(reservationId).orElseThrow().getUserId();
        ResponseEntity<Void> response = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(userId),
            Void.class,
            reservationId
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private void assertWaitlistStatus(long waitlistId, WaitlistStatus expected) {
        assertThat(waitlistRepository.findById(waitlistId).orElseThrow().getStatus())
            .isEqualTo(expected);
    }

    private void assertSlotInvariant() {
        Slot slot = slotRepository.findById(SLOT_ID).orElseThrow();
        long activeReservations = reservationRepository.countBySlotIdAndStatus(
            SLOT_ID,
            ReservationStatus.RESERVED
        );
        assertThat(slot.getReservedCount()).isEqualTo(1);
        assertThat(activeReservations).isEqualTo(1);
        assertThat(slot.getReservedCount()).isLessThanOrEqualTo(slot.getCapacity());
    }

    private record ClaimRequest(long userId, long waitlistId) {
    }

    private record ClaimAttempt(
        long userId,
        long waitlistId,
        ResponseEntity<String> response
    ) {
    }
}
