package com.waitflow.reservation.controller;

import static com.waitflow.support.UserApiTestRequest.signIn;
import static com.waitflow.support.UserApiTestRequest.userEntity;
import static com.waitflow.support.UserApiTestRequest.userHeaders;
import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationRescheduleRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.dto.UserReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.domain.SlotStatus;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
    "UPDATE slots SET reserved_count = 0"
})
class ReservationControllerIntegrationTest {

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
    private WaitlistRepository waitlistRepository;

    @Test
    void createsReservationAndIncreasesSlotCount() {
        ResponseEntity<ReservationResponse> response = createReservation(1L, 1L);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().slotId()).isEqualTo(1L);
        assertThat(response.getBody().userId()).isEqualTo(1L);
        assertThat(response.getBody().status()).isEqualTo(ReservationStatus.RESERVED);

        Slot slot = slotRepository.findById(1L).orElseThrow();
        assertThat(slot.getReservedCount()).isEqualTo(1);
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
    }

    @Test
    void requiresUserContextForUserApi() {
        ResponseEntity<ErrorResponse> response = restTemplate.getForEntity(
            "/api/v1/me/reservations",
            ErrorResponse.class
        );

        assertError(response, HttpStatus.UNAUTHORIZED, "USER_AUTHENTICATION_REQUIRED");
    }

    @Test
    void ignoresUserIdInRequestBodyAndUsesSessionUser() {
        ResponseEntity<ReservationResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(2L, Map.of("userId", 1L)),
            ReservationResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(reservationRepository.findAll())
            .extracting(Reservation::getUserId)
            .containsExactly(2L);
    }

    @Test
    void getsUserReservationsWithSlotDetailsNewestFirst() {
        ReservationResponse first = createReservation(1L, 1L).getBody();
        ReservationResponse second = createReservation(2L, 1L).getBody();
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();

        ResponseEntity<UserReservationResponse[]> response = restTemplate.exchange(
            "/api/v1/me/reservations",
            HttpMethod.GET,
            userEntity(1L),
            UserReservationResponse[].class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody())
            .extracting(UserReservationResponse::reservationId)
            .containsExactly(second.reservationId(), first.reservationId());
        assertThat(response.getBody()[0].serviceName()).isEqualTo("Standard Wash");
        assertThat(response.getBody()[0].startAt()).isNotNull();
    }

    @Test
    void rejectsReservationLookupForUnknownCredentials() {
        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/me/reservations",
            HttpMethod.GET,
            userEntity(999999L),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.UNAUTHORIZED, "USER_AUTHENTICATION_REQUIRED");
    }

    @Test
    void rejectsDuplicateActiveReservation() {
        createReservation(2L, 1L);

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/slots/2/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(null)),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "ALREADY_RESERVED");
        assertThat(slotRepository.findById(2L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void rejectsReservationWhenSlotIsFullWithoutCreatingExtraReservation() {
        createReservation(1L, 1L);

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(2L, new ReservationCreateRequest(null)),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "SLOT_FULL");
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
    }

    @Test
    void cancelsReservationAndDecreasesSlotCountInOneTransaction() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();

        ResponseEntity<Void> response = cancelReservation(created.reservationId(), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Reservation reservation = reservationRepository.findById(created.reservationId())
            .orElseThrow();
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.CANCELED);
        assertThat(reservation.getCanceledAt()).isNotNull();
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void rejectsCancellationByAnotherUser() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(2L),
            ErrorResponse.class,
            created.reservationId()
        );

        assertError(response, HttpStatus.FORBIDDEN, "USER_CONTEXT_MISMATCH");
        assertThat(reservationRepository.findById(created.reservationId()).orElseThrow().getStatus())
            .isEqualTo(ReservationStatus.RESERVED);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void notifiesWaitingUsersAfterCancellationCommit() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        Waitlist first = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));
        Waitlist second = waitlistRepository.saveAndFlush(Waitlist.create(3L, 1L));

        ResponseEntity<Void> response = cancelReservation(created.reservationId(), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(waitlistRepository.findById(first.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(waitlistRepository.findById(first.getId()).orElseThrow().getNotifiedAt())
            .isNotNull();
        assertThat(waitlistRepository.findById(second.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void reservesClaimedWaitlistAndRequeuesOtherUsersWhenSlotBecomesFull() {
        Waitlist winner = Waitlist.createCondition(
            2L,
            "Premium Wash",
            OffsetDateTime.parse("2026-10-25T18:00:00+09:00"),
            OffsetDateTime.parse("2026-10-25T21:00:00+09:00")
        );
        winner.markNotified(1L);
        winner = waitlistRepository.saveAndFlush(winner);

        Waitlist other = Waitlist.create(3L, 1L);
        other.markNotified();
        other = waitlistRepository.saveAndFlush(other);

        ResponseEntity<ReservationResponse> response = createReservation(
            1L,
            2L,
            winner.getId()
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Waitlist reserved = waitlistRepository.findById(winner.getId()).orElseThrow();
        assertThat(reserved.getStatus()).isEqualTo(WaitlistStatus.RESERVED);
        assertThat(reserved.getMatchedSlotId()).isEqualTo(1L);

        Waitlist requeued = waitlistRepository.findById(other.getId()).orElseThrow();
        assertThat(requeued.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(requeued.getMatchedSlotId()).isNull();
        assertThat(requeued.getNotifiedAt()).isNull();
    }

    @Test
    void rejectsWaitlistClaimForAnotherUserWithoutCreatingReservation() {
        Waitlist waitlist = Waitlist.create(2L, 1L);
        waitlist.markNotified();
        waitlist = waitlistRepository.saveAndFlush(waitlist);

        ResponseEntity<ErrorResponse> response = createReservation(
            1L,
            3L,
            waitlist.getId(),
            null,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "WAITLIST_RESERVATION_MISMATCH");
        assertThat(reservationRepository.count()).isZero();
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void rejectsWaitlistClaimBeforeNotification() {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));

        ResponseEntity<ErrorResponse> response = createReservation(
            1L,
            2L,
            waitlist.getId(),
            null,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "WAITLIST_NOT_NOTIFIED");
        assertThat(reservationRepository.count()).isZero();
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void requeuesNotifiedUsersWhenDirectReservationTakesLastCapacity() {
        Waitlist waitlist = Waitlist.create(2L, 1L);
        waitlist.markNotified();
        waitlist = waitlistRepository.saveAndFlush(waitlist);

        ResponseEntity<ReservationResponse> response = createReservation(1L, 1L);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Waitlist requeued = waitlistRepository.findById(waitlist.getId()).orElseThrow();
        assertThat(requeued.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(requeued.getMatchedSlotId()).isNull();
        assertThat(requeued.getNotifiedAt()).isNull();
    }

    @Test
    void convergesConcurrentWaitlistClaimsToOneReservation() throws Exception {
        Waitlist first = Waitlist.create(2L, 1L);
        first.markNotified();
        first = waitlistRepository.saveAndFlush(first);

        Waitlist second = Waitlist.create(3L, 1L);
        second.markNotified();
        second = waitlistRepository.saveAndFlush(second);

        signIn(restTemplate, 2L, 3L);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Long firstId = first.getId();
            Long secondId = second.getId();
            Future<ResponseEntity<ReservationResponse>> firstRequest = executor.submit(() -> {
                ready.countDown();
                start.await();
                return createReservation(1L, 2L, firstId);
            });
            Future<ResponseEntity<ReservationResponse>> secondRequest = executor.submit(() -> {
                ready.countDown();
                start.await();
                return createReservation(1L, 3L, secondId);
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<HttpStatus> statuses = List.of(
                getCompletedResponse(firstRequest).getStatusCode(),
                getCompletedResponse(secondRequest).getStatusCode()
            ).stream().map(status -> HttpStatus.valueOf(status.value())).toList();
            assertThat(statuses).containsExactlyInAnyOrder(
                HttpStatus.CREATED,
                HttpStatus.CONFLICT
            );
        } finally {
            executor.shutdownNow();
        }

        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(waitlistRepository.findAll().stream().map(Waitlist::getStatus).toList())
            .containsExactlyInAnyOrder(WaitlistStatus.RESERVED, WaitlistStatus.WAITING);
    }

    @Test
    void includesWaitlistIdInIdempotencyPayload() {
        Waitlist waitlist = Waitlist.create(2L, 1L);
        waitlist.markNotified();
        waitlist = waitlistRepository.saveAndFlush(waitlist);

        ResponseEntity<ReservationResponse> first = createReservation(
            1L,
            2L,
            waitlist.getId(),
            "waitlist-reservation-1",
            ReservationResponse.class
        );
        ResponseEntity<ErrorResponse> changedPayload = createReservation(
            1L,
            2L,
            null,
            "waitlist-reservation-1",
            ErrorResponse.class
        );

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertError(changedPayload, HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void rejectsRepeatedCancellation() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        cancelReservation(created.reservationId(), Void.class);

        ResponseEntity<ErrorResponse> response = cancelReservation(
            created.reservationId(),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "ALREADY_CANCELED");
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void reschedulesReservationAndNotifiesWaitlistForTheVacatedSlot() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(2L, 1L));

        ResponseEntity<ReservationResponse> response = rescheduleReservation(
            created.reservationId(),
            2L,
            ReservationResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().reservationId()).isEqualTo(created.reservationId());
        assertThat(response.getBody().slotId()).isEqualTo(2L);
        Reservation reservation = reservationRepository.findById(created.reservationId())
            .orElseThrow();
        assertThat(reservation.getSlotId()).isEqualTo(2L);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
        assertThat(slotRepository.findById(2L).orElseThrow().getReservedCount()).isEqualTo(1);
        assertThat(waitlistRepository.findById(waitlist.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void requeuesNotifiedUsersWhenRescheduleTakesLastCapacity() {
        createReservation(2L, 2L);
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        Waitlist notified = Waitlist.create(3L, 2L);
        notified.markNotified();
        notified = waitlistRepository.saveAndFlush(notified);

        ResponseEntity<ReservationResponse> response = rescheduleReservation(
            created.reservationId(),
            2L,
            ReservationResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Waitlist requeued = waitlistRepository.findById(notified.getId()).orElseThrow();
        assertThat(requeued.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(requeued.getMatchedSlotId()).isNull();
        assertThat(requeued.getNotifiedAt()).isNull();
    }

    @Test
    void keepsNotifiedUsersWhenRescheduleLeavesCapacity() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        Waitlist notified = Waitlist.create(3L, 2L);
        notified.markNotified();
        notified = waitlistRepository.saveAndFlush(notified);

        rescheduleReservation(created.reservationId(), 2L, ReservationResponse.class);

        assertThat(waitlistRepository.findById(notified.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void keepsOriginalReservationWhenRescheduleTargetIsFull() {
        ReservationResponse original = createReservation(1L, 1L).getBody();
        assertThat(original).isNotNull();
        createReservation(2L, 2L);
        createReservation(2L, 3L);

        ResponseEntity<ErrorResponse> response = rescheduleReservation(
            original.reservationId(),
            2L,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "SLOT_FULL");
        assertThat(reservationRepository.findById(original.reservationId()).orElseThrow().getSlotId())
            .isEqualTo(1L);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
        assertThat(slotRepository.findById(2L).orElseThrow().getReservedCount()).isEqualTo(2);
    }

    @Test
    void rejectsRescheduleToTheCurrentSlotWithoutChangingCounts() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();

        ResponseEntity<ErrorResponse> response = rescheduleReservation(
            created.reservationId(),
            1L,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "RESERVATION_SAME_SLOT");
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void keepsOriginalReservationWhenRescheduleTargetIsClosed() {
        ReservationResponse original = createReservation(1L, 1L).getBody();
        assertThat(original).isNotNull();
        OffsetDateTime startAt = OffsetDateTime.parse("2099-01-02T10:00:00+09:00");
        Slot closedTarget = Slot.create(
            "closed-reschedule-target-" + System.nanoTime(),
            startAt,
            startAt.plusHours(1),
            1
        );
        closedTarget.changeStatus(SlotStatus.CLOSED);
        closedTarget = slotRepository.saveAndFlush(closedTarget);

        ResponseEntity<ErrorResponse> response = rescheduleReservation(
            original.reservationId(),
            closedTarget.getId(),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "SLOT_CLOSED");
        assertThat(reservationRepository.findById(original.reservationId()).orElseThrow().getSlotId())
            .isEqualTo(1L);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
        assertThat(slotRepository.findById(closedTarget.getId()).orElseThrow().getReservedCount())
            .isZero();
    }

    @Test
    void rejectsReschedulingCanceledReservation() {
        ReservationResponse created = createReservation(1L, 1L).getBody();
        assertThat(created).isNotNull();
        cancelReservation(created.reservationId(), Void.class);

        ResponseEntity<ErrorResponse> response = rescheduleReservation(
            created.reservationId(),
            2L,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "ALREADY_CANCELED");
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
        assertThat(slotRepository.findById(2L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void allowsOnlyOneConcurrentRescheduleIntoTheLastTargetCapacity() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        OffsetDateTime startAt = OffsetDateTime.parse("2099-01-01T10:00:00+09:00");
        Slot firstSource = slotRepository.saveAndFlush(Slot.create(
            "reschedule-source-a-" + suffix,
            startAt,
            startAt.plusHours(1),
            1
        ));
        Slot secondSource = slotRepository.saveAndFlush(Slot.create(
            "reschedule-source-b-" + suffix,
            startAt.plusHours(1),
            startAt.plusHours(2),
            1
        ));
        Slot target = slotRepository.saveAndFlush(Slot.create(
            "reschedule-target-" + suffix,
            startAt.plusHours(2),
            startAt.plusHours(3),
            1
        ));
        ReservationResponse first = createReservation(firstSource.getId(), 1L).getBody();
        ReservationResponse second = createReservation(secondSource.getId(), 2L).getBody();
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<ResponseEntity<String>> firstRequest = executor.submit(() -> {
                ready.countDown();
                start.await();
                return rescheduleReservation(first.reservationId(), target.getId(), String.class);
            });
            Future<ResponseEntity<String>> secondRequest = executor.submit(() -> {
                ready.countDown();
                start.await();
                return rescheduleReservation(second.reservationId(), target.getId(), String.class);
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(List.of(
                firstRequest.get(10, TimeUnit.SECONDS).getStatusCode(),
                secondRequest.get(10, TimeUnit.SECONDS).getStatusCode()
            )).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
        } finally {
            executor.shutdownNow();
        }

        assertThat(slotRepository.findById(target.getId()).orElseThrow().getReservedCount())
            .isEqualTo(1);
        int remainingSourceReservations = slotRepository.findById(firstSource.getId())
            .orElseThrow()
            .getReservedCount()
            + slotRepository.findById(secondSource.getId()).orElseThrow().getReservedCount();
        assertThat(remainingSourceReservations).isEqualTo(1);
        assertThat(reservationRepository.countBySlotIdAndStatus(
            target.getId(),
            ReservationStatus.RESERVED
        )).isEqualTo(1);
    }

    @Test
    void rejectsUnknownUserCredentials() {
        ResponseEntity<ErrorResponse> response = createReservation(
            1L,
            999999L,
            null,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.UNAUTHORIZED, "USER_AUTHENTICATION_REQUIRED");
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void rejectsUnknownReservationCancellation() {
        ResponseEntity<ErrorResponse> response = cancelReservation(
            999999L,
            ErrorResponse.class
        );

        assertError(response, HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND");
    }

    @Test
    void replaysReservationForTheSameIdempotencyKey() {
        ResponseEntity<ReservationResponse> first = createReservation(
            1L,
            1L,
            "reservation-create-1"
        );
        ResponseEntity<ReservationResponse> replay = createReservation(
            1L,
            1L,
            "reservation-create-1"
        );

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getBody()).isEqualTo(first.getBody());
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void rejectsReusingIdempotencyKeyForAnotherRequest() {
        createReservation(2L, 1L, "reservation-create-reused");

        ResponseEntity<ErrorResponse> response = createReservation(
            2L,
            2L,
            "reservation-create-reused",
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED");
        assertThat(reservationRepository.countBySlotIdAndStatus(
            2L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(2L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void rollsBackIdempotencyKeyWhenReservationFails() {
        ResponseEntity<ErrorResponse> failed = createReservation(
            999999L,
            1L,
            "reservation-create-retry-after-failure",
            ErrorResponse.class
        );

        assertError(failed, HttpStatus.NOT_FOUND, "SLOT_NOT_FOUND");

        ResponseEntity<ReservationResponse> retried = createReservation(
            1L,
            1L,
            "reservation-create-retry-after-failure"
        );

        assertThat(retried.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retried.getBody()).isNotNull();
        assertThat(retried.getBody().userId()).isEqualTo(1L);
    }

    @Test
    void rejectsIdempotencyKeyLongerThanOneHundredCharacters() {
        ResponseEntity<ErrorResponse> response = createReservation(
            1L,
            1L,
            "x".repeat(101),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY");
        assertThat(reservationRepository.count()).isZero();
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void serializesConcurrentRequestsWithTheSameIdempotencyKey() throws Exception {
        int requestCount = 10;
        signIn(restTemplate, 1L);
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<ResponseEntity<ReservationResponse>>> futures = IntStream
                .range(0, requestCount)
                .mapToObj(index -> executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return createReservation(1L, 1L, "reservation-create-concurrent");
                }))
                .toList();

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<ResponseEntity<ReservationResponse>> responses = futures.stream()
                .map(this::getCompletedResponse)
                .toList();
            assertThat(responses)
                .allMatch(response -> response.getStatusCode() == HttpStatus.CREATED);
            assertThat(new HashSet<>(responses.stream()
                .map(ResponseEntity::getBody)
                .toList())).hasSize(1);
        } finally {
            executor.shutdownNow();
        }

        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    private ResponseEntity<ReservationResponse> createReservation(long slotId, long userId) {
        return createReservation(slotId, userId, (Long) null);
    }

    private ResponseEntity<ReservationResponse> createReservation(
        long slotId,
        long userId,
        Long waitlistId
    ) {
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/reservations",
            HttpMethod.POST,
            userEntity(userId, new ReservationCreateRequest(waitlistId)),
            ReservationResponse.class,
            slotId
        );
    }

    private ResponseEntity<ReservationResponse> createReservation(
        long slotId,
        long userId,
        String idempotencyKey
    ) {
        return createReservation(
            slotId,
            userId,
            null,
            idempotencyKey,
            ReservationResponse.class
        );
    }

    private <T> ResponseEntity<T> createReservation(
        long slotId,
        long userId,
        String idempotencyKey,
        Class<T> responseType
    ) {
        return createReservation(slotId, userId, null, idempotencyKey, responseType);
    }

    private <T> ResponseEntity<T> createReservation(
        long slotId,
        long userId,
        Long waitlistId,
        String idempotencyKey,
        Class<T> responseType
    ) {
        HttpHeaders headers = userHeaders(userId);
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/reservations",
            HttpMethod.POST,
            new HttpEntity<>(new ReservationCreateRequest(waitlistId), headers),
            responseType,
            slotId
        );
    }

    private ResponseEntity<ReservationResponse> getCompletedResponse(
        Future<ResponseEntity<ReservationResponse>> future
    ) {
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new AssertionError("Concurrent idempotency request did not complete", exception);
        }
    }

    private <T> ResponseEntity<T> cancelReservation(long reservationId, Class<T> responseType) {
        long userId = reservationRepository.findById(reservationId)
            .map(Reservation::getUserId)
            .orElse(1L);
        return restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(userId),
            responseType,
            reservationId
        );
    }

    private <T> ResponseEntity<T> rescheduleReservation(
        long reservationId,
        long targetSlotId,
        Class<T> responseType
    ) {
        long userId = reservationRepository.findById(reservationId)
            .map(Reservation::getUserId)
            .orElse(1L);
        return restTemplate.exchange(
            "/api/v1/reservations/{reservationId}/slot",
            HttpMethod.PATCH,
            userEntity(userId, new ReservationRescheduleRequest(targetSlotId)),
            responseType,
            reservationId
        );
    }

    private static void assertError(
        ResponseEntity<ErrorResponse> response,
        HttpStatus status,
        String code
    ) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(code);
    }
}

