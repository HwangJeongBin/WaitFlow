package com.waitflow.reservation.controller;

import static com.waitflow.support.UserApiTestRequest.userEntity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationHoldResponse;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.reservation.service.ReservationHoldStore;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "waitflow.cache.slot.enabled=false",
        "waitflow.reservation.hold-ttl=5s"
    }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class ReservationHoldControllerIntegrationTest {

    private static final String HOLD_DATA_KEY_PREFIX = "{waitflow:hold}:data:";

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
    private ReservationRepository reservationRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @MockitoSpyBean
    private ReservationHoldStore holdStore;

    @BeforeEach
    void clearRedis() {
        redisTemplate.getConnectionFactory()
            .getConnection()
            .serverCommands()
            .flushDb();
    }

    @Test
    void confirmsHoldOnlyOnceAndReplaysReservation() {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();
        assertThat(redisTemplate.getExpire(
            HOLD_DATA_KEY_PREFIX + hold.holdId(),
            TimeUnit.MILLISECONDS
        )).isBetween(1L, 5_000L);

        ResponseEntity<ReservationResponse> confirmed = confirmHold(
            hold.holdId(),
            ReservationResponse.class
        );
        ResponseEntity<ReservationResponse> replayed = confirmHold(
            hold.holdId(),
            ReservationResponse.class
        );

        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replayed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replayed.getBody()).isEqualTo(confirmed.getBody());
        assertThat(reservationRepository.findByHoldId(hold.holdId())).isPresent();
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
        assertThat(redisTemplate.hasKey(HOLD_DATA_KEY_PREFIX + hold.holdId())).isFalse();
    }

    @Test
    void requeuesNotifiedUsersWhenConfirmedHoldTakesLastCapacity() {
        Waitlist notified = saveNotifiedWaitlist(3L, 1L);

        confirmNewHold(1L, 1L);

        Waitlist requeued = waitlistRepository.findById(notified.getId()).orElseThrow();
        assertThat(requeued.getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(requeued.getMatchedSlotId()).isNull();
        assertThat(requeued.getNotifiedAt()).isNull();
    }

    @Test
    void keepsNotifiedUsersWhenConfirmedHoldLeavesCapacity() {
        Waitlist notified = saveNotifiedWaitlist(3L, 2L);

        confirmNewHold(2L, 1L);

        assertThat(waitlistRepository.findById(notified.getId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void notifiesUserAgainWhenReservationMadeFromHoldIsCanceled() {
        Waitlist notified = saveNotifiedWaitlist(3L, 1L);
        ReservationResponse reservation = confirmNewHold(1L, 1L);

        ResponseEntity<Void> canceled = restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            reservation.reservationId()
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Waitlist renotified = waitlistRepository.findById(notified.getId()).orElseThrow();
        assertThat(renotified.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(renotified.getNotifiedAt()).isAfter(notified.getNotifiedAt());
    }

    @Test
    void limitsActiveHoldsToRemainingCapacityAndReleasesCanceledHold() {
        ReservationHoldResponse first = createHold(1L, 1L).getBody();
        assertThat(first).isNotNull();

        ResponseEntity<ErrorResponse> rejected = createHold(1L, 2L, ErrorResponse.class);
        assertError(rejected, HttpStatus.CONFLICT, "HOLD_UNAVAILABLE");

        ResponseEntity<Void> canceled = restTemplate.exchange(
            "/api/v1/holds/{holdId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            first.holdId()
        );
        ResponseEntity<ReservationHoldResponse> second = createHold(1L, 2L);

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void rejectsHoldConfirmationAndCancellationByAnotherUser() {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();

        ResponseEntity<ErrorResponse> confirmation = restTemplate.exchange(
            "/api/v1/holds/{holdId}/confirm",
            HttpMethod.POST,
            userEntity(2L),
            ErrorResponse.class,
            hold.holdId()
        );
        ResponseEntity<ErrorResponse> cancellation = restTemplate.exchange(
            "/api/v1/holds/{holdId}",
            HttpMethod.DELETE,
            userEntity(2L),
            ErrorResponse.class,
            hold.holdId()
        );

        assertError(confirmation, HttpStatus.FORBIDDEN, "USER_CONTEXT_MISMATCH");
        assertError(cancellation, HttpStatus.FORBIDDEN, "USER_CONTEXT_MISMATCH");
        assertThat(reservationRepository.count()).isZero();
        assertThat(redisTemplate.hasKey(HOLD_DATA_KEY_PREFIX + hold.holdId())).isTrue();
    }

    @Test
    void findsActiveHoldByUserAndReturnsNoContentAfterRelease() {
        ReservationHoldResponse created = createHold(2L, 1L).getBody();
        assertThat(created).isNotNull();

        ResponseEntity<ReservationHoldResponse> active = restTemplate.exchange(
            "/api/v1/me/holds/active",
            HttpMethod.GET,
            userEntity(1L),
            ReservationHoldResponse.class
        );
        restTemplate.exchange(
            "/api/v1/holds/{holdId}",
            HttpMethod.DELETE,
            userEntity(1L),
            Void.class,
            created.holdId()
        );
        ResponseEntity<ReservationHoldResponse> released = restTemplate.exchange(
            "/api/v1/me/holds/active",
            HttpMethod.GET,
            userEntity(1L),
            ReservationHoldResponse.class
        );

        assertThat(active.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(active.getBody()).isEqualTo(created);
        assertThat(released.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void rejectsAnotherActiveHoldForSameUserAcrossSlots() {
        createHold(2L, 1L);

        ResponseEntity<ErrorResponse> response = createHold(3L, 1L, ErrorResponse.class);

        assertError(response, HttpStatus.CONFLICT, "ALREADY_HELD");
    }

    @Test
    void rejectsExpiredHoldWithoutChangingPostgresql() throws Exception {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();

        redisTemplate.expire(
            HOLD_DATA_KEY_PREFIX + hold.holdId(),
            Duration.ofMillis(100)
        );
        Thread.sleep(200);
        ResponseEntity<ErrorResponse> response = confirmHold(
            hold.holdId(),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.GONE, "HOLD_NOT_FOUND_OR_EXPIRED");
        assertThat(reservationRepository.count()).isZero();
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isZero();
    }

    @Test
    void postgresqlRejectsConfirmationWhenCapacityWasTakenAfterHold() {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();
        ResponseEntity<ReservationResponse> directReservation = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(2L, new ReservationCreateRequest(null)),
            ReservationResponse.class
        );

        ResponseEntity<ErrorResponse> response = confirmHold(
            hold.holdId(),
            ErrorResponse.class
        );

        assertThat(directReservation.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertError(response, HttpStatus.CONFLICT, "SLOT_FULL");
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void confirmsConcurrentRequestsForSameHoldOnlyOnce() throws Exception {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();
        int requestCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<ResponseEntity<ReservationResponse>>> futures = IntStream
                .range(0, requestCount)
                .mapToObj(index -> executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return confirmHold(hold.holdId(), ReservationResponse.class);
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

    @Test
    void replaysReservationWhenAnotherRequestConfirmsBeforeHoldLookup() {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();
        AtomicBoolean firstLookup = new AtomicBoolean(true);
        AtomicReference<ResponseEntity<ReservationResponse>> winner = new AtomicReference<>();
        doAnswer(invocation -> {
            if (firstLookup.compareAndSet(true, false)) {
                winner.set(confirmHold(hold.holdId(), ReservationResponse.class));
            }
            return invocation.callRealMethod();
        }).when(holdStore).get(hold.holdId());

        ResponseEntity<ReservationResponse> delayed = confirmHold(
            hold.holdId(),
            ReservationResponse.class
        );

        assertThat(winner.get()).isNotNull();
        assertThat(winner.get().getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(delayed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(delayed.getBody()).isEqualTo(winner.get().getBody());
        assertThat(reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        )).isEqualTo(1);
        assertThat(slotRepository.findById(1L).orElseThrow().getReservedCount()).isEqualTo(1);
    }

    @Test
    void keepsPostgresqlConsistentWhenExpiryRacesWithConfirmation() throws Exception {
        ReservationHoldResponse hold = createHold(1L, 1L).getBody();
        assertThat(hold).isNotNull();
        redisTemplate.expire(
            HOLD_DATA_KEY_PREFIX + hold.holdId(),
            Duration.ofMillis(100)
        );
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();

        ResponseEntity<String> response;
        try {
            Future<ResponseEntity<String>> confirmation = executor.schedule(
                () -> confirmHold(hold.holdId(), String.class),
                100,
                TimeUnit.MILLISECONDS
            );
            response = confirmation.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.GONE);
        long activeReservations = reservationRepository.countBySlotIdAndStatus(
            1L,
            ReservationStatus.RESERVED
        );
        int reservedCount = slotRepository.findById(1L).orElseThrow().getReservedCount();
        assertThat(activeReservations).isIn(0L, 1L);
        assertThat(reservedCount).isEqualTo(Math.toIntExact(activeReservations));
    }

    private Waitlist saveNotifiedWaitlist(long userId, long slotId) {
        Waitlist waitlist = Waitlist.create(userId, slotId);
        waitlist.markNotified();
        waitlist = waitlistRepository.saveAndFlush(waitlist);
        return waitlistRepository.findById(waitlist.getId()).orElseThrow();
    }

    private ReservationResponse confirmNewHold(long slotId, long userId) {
        ReservationHoldResponse hold = createHold(slotId, userId).getBody();
        assertThat(hold).isNotNull();
        ResponseEntity<ReservationResponse> confirmed = confirmHold(
            hold.holdId(),
            ReservationResponse.class
        );
        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(confirmed.getBody()).isNotNull();
        return confirmed.getBody();
    }

    private ResponseEntity<ReservationHoldResponse> createHold(long slotId, long userId) {
        return createHold(slotId, userId, ReservationHoldResponse.class);
    }

    private <T> ResponseEntity<T> createHold(long slotId, long userId, Class<T> responseType) {
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/holds",
            HttpMethod.POST,
            userEntity(userId),
            responseType,
            slotId
        );
    }

    private <T> ResponseEntity<T> confirmHold(String holdId, Class<T> responseType) {
        return restTemplate.exchange(
            "/api/v1/holds/{holdId}/confirm",
            HttpMethod.POST,
            userEntity(1L),
            responseType,
            holdId
        );
    }

    private ResponseEntity<ReservationResponse> getCompletedResponse(
        Future<ResponseEntity<ReservationResponse>> future
    ) {
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new AssertionError("Concurrent hold confirmation did not complete", exception);
        }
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
