package com.waitflow.waitlist.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.domain.WaitlistType;
import com.waitflow.waitlist.dto.ConditionalWaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistResponse;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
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
    "DELETE FROM waitlists",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class WaitlistControllerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Test
    void registersWaitlistForFullSlot() {
        reserve(1L, 10L);

        ResponseEntity<WaitlistResponse> response = register(1L, 1L);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().slotId()).isEqualTo(1L);
        assertThat(response.getBody().userId()).isEqualTo(1L);
        assertThat(response.getBody().status()).isEqualTo(WaitlistStatus.WAITING);
    }

    @Test
    void rejectsWaitlistWhenSlotIsAvailable() {
        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/waitlists",
            HttpMethod.POST,
            userEntity(1L, new WaitlistCreateRequest(1L)),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "SLOT_AVAILABLE");
        assertThat(waitlistRepository.count()).isZero();
    }

    @Test
    void rejectsDuplicateActiveWaitlist() {
        reserve(1L, 10L);
        register(1L, 1L);

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/waitlists",
            HttpMethod.POST,
            userEntity(1L, new WaitlistCreateRequest(1L)),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "ALREADY_WAITING");
        assertThat(waitlistRepository.count()).isEqualTo(1);
    }

    @Test
    void rejectsWaitlistForUserWithActiveReservation() {
        reserve(1L, 1L);

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/slots/1/waitlists",
            HttpMethod.POST,
            userEntity(1L, new WaitlistCreateRequest(1L)),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "ALREADY_RESERVED");
    }

    @Test
    void cancelsWaitlistIdempotently() {
        reserve(1L, 10L);
        WaitlistResponse registered = register(1L, 1L).getBody();
        assertThat(registered).isNotNull();

        ResponseEntity<Void> first = cancel(registered.waitlistId(), Void.class);
        ResponseEntity<Void> second = cancel(registered.waitlistId(), Void.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Waitlist waitlist = waitlistRepository.findById(registered.waitlistId()).orElseThrow();
        assertThat(waitlist.getStatus()).isEqualTo(WaitlistStatus.CANCELED);
    }

    @Test
    void rejectsWaitlistCancellationByAnotherUser() {
        reserve(1L, 10L);
        WaitlistResponse registered = register(1L, 1L).getBody();
        assertThat(registered).isNotNull();

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/waitlists/{waitlistId}",
            HttpMethod.DELETE,
            userEntity(2L),
            ErrorResponse.class,
            registered.waitlistId()
        );

        assertError(response, HttpStatus.FORBIDDEN, "USER_CONTEXT_MISMATCH");
        assertThat(waitlistRepository.findById(registered.waitlistId()).orElseThrow().getStatus())
            .isEqualTo(WaitlistStatus.WAITING);
    }

    @Test
    void getsAllUserWaitlistsNewestFirst() {
        reserve(1L, 10L);
        register(1L, 1L);

        reserve(2L, 9L);
        reserve(2L, 8L);
        register(2L, 1L);

        ResponseEntity<WaitlistResponse[]> response = restTemplate.exchange(
            "/api/v1/users/1/waitlists",
            HttpMethod.GET,
            userEntity(1L),
            WaitlistResponse[].class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody()).extracting(WaitlistResponse::slotId)
            .containsExactly(2L, 1L);
    }

    @Test
    void returnsNotFoundForUnknownWaitlist() {
        ResponseEntity<ErrorResponse> response = cancel(999999L, ErrorResponse.class);

        assertError(response, HttpStatus.NOT_FOUND, "WAITLIST_NOT_FOUND");
    }

    @Test
    void registersConditionAndNotifiesItWhenMatchingSlotIsCanceled() {
        ReservationResponse reservation = reserve(1L, 10L).getBody();
        assertThat(reservation).isNotNull();
        ConditionalWaitlistCreateRequest request = new ConditionalWaitlistCreateRequest(
            1L,
            "premium wash",
            OffsetDateTime.parse("2026-10-25T18:00:00+09:00"),
            OffsetDateTime.parse("2026-10-25T21:00:00+09:00")
        );

        ResponseEntity<WaitlistResponse> registered = restTemplate.exchange(
            "/api/v1/waitlists/conditions",
            HttpMethod.POST,
            userEntity(1L, request),
            WaitlistResponse.class
        );
        restTemplate.exchange(
            "/api/v1/reservations/{reservationId}",
            HttpMethod.DELETE,
            userEntity(10L),
            Void.class,
            reservation.reservationId()
        );

        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(registered.getBody()).isNotNull();
        assertThat(registered.getBody().type()).isEqualTo(WaitlistType.CONDITION);
        assertThat(registered.getBody().slotId()).isNull();
        Waitlist saved = waitlistRepository.findById(registered.getBody().waitlistId())
            .orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(saved.getMatchedSlotId()).isEqualTo(1L);
    }

    @Test
    void rejectsConditionWhenMatchingSlotIsAlreadyAvailable() {
        ConditionalWaitlistCreateRequest request = new ConditionalWaitlistCreateRequest(
            1L,
            "Premium Wash",
            OffsetDateTime.parse("2026-10-25T19:00:00+09:00"),
            OffsetDateTime.parse("2026-10-25T20:00:00+09:00")
        );

        ResponseEntity<ErrorResponse> response = restTemplate.exchange(
            "/api/v1/waitlists/conditions",
            HttpMethod.POST,
            userEntity(1L, request),
            ErrorResponse.class
        );

        assertError(response, HttpStatus.CONFLICT, "SLOT_AVAILABLE");
    }

    private ResponseEntity<ReservationResponse> reserve(long slotId, long userId) {
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/reservations",
            HttpMethod.POST,
            userEntity(userId, new ReservationCreateRequest(userId)),
            ReservationResponse.class,
            slotId
        );
    }

    private ResponseEntity<WaitlistResponse> register(long slotId, long userId) {
        return restTemplate.exchange(
            "/api/v1/slots/{slotId}/waitlists",
            HttpMethod.POST,
            userEntity(userId, new WaitlistCreateRequest(userId)),
            WaitlistResponse.class,
            slotId
        );
    }

    private <T> ResponseEntity<T> cancel(long waitlistId, Class<T> responseType) {
        long userId = waitlistRepository.findById(waitlistId)
            .map(Waitlist::getUserId)
            .orElse(1L);
        return restTemplate.exchange(
            "/api/v1/waitlists/{waitlistId}",
            HttpMethod.DELETE,
            userEntity(userId),
            responseType,
            waitlistId
        );
    }

    private static HttpEntity<Void> userEntity(long userId) {
        return new HttpEntity<>(userHeaders(userId));
    }

    private static <T> HttpEntity<T> userEntity(long userId, T body) {
        return new HttpEntity<>(body, userHeaders(userId));
    }

    private static HttpHeaders userHeaders(long userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(DemoUserContext.HEADER_NAME, Long.toString(userId));
        return headers;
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

