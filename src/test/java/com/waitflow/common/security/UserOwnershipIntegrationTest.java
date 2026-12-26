package com.waitflow.common.security;

import static com.waitflow.support.UserApiTestRequest.userEntity;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 공격자(2번)가 요청의 사용자 ID를 1번으로 바꾸거나 1번의 자원 ID를 알아도 접근하지 못한다. */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "waitflow.reservation.hold-ttl=60s"
)
class UserOwnershipIntegrationTest {

    private static final long OWNER = 1L;
    private static final long ATTACKER = 2L;
    private static final long OTHER = 3L;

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
    private SlotRepository slotRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void clearUserData() {
        jdbcTemplate.execute(
            "TRUNCATE reservation_idempotency_keys, waitlists, reservations CASCADE"
        );
        jdbcTemplate.update("UPDATE slots SET reserved_count = 0");
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    @Test
    void listsOnlyOwnReservations() {
        long slotId = newSlot();
        reserve(slotId, OWNER);

        assertThat(get("/api/v1/me/reservations?userId=1", ATTACKER).getBody()).isEmpty();
        assertThat(get("/api/v1/me/reservations?userId=2", OWNER).getBody()).hasSize(1);
        assertThat(get("/api/v1/users/1/reservations", ATTACKER).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void findsOnlyOwnActiveHold() {
        long slotId = newSlot();
        send(HttpMethod.POST, "/api/v1/slots/" + slotId + "/holds", OWNER, null);

        assertThat(get("/api/v1/me/holds/active?userId=1", ATTACKER).getStatusCode())
            .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(get("/api/v1/me/holds/active?userId=2", OWNER).getBody().get("userId").asLong())
            .isEqualTo(OWNER);
        assertThat(get("/api/v1/users/1/holds/active", ATTACKER).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void listsOnlyOwnWaitlists() {
        long slotId = fullSlot();
        send(HttpMethod.POST, "/api/v1/slots/" + slotId + "/waitlists", OWNER, null);

        assertThat(get("/api/v1/me/waitlists?userId=1", ATTACKER).getBody()).isEmpty();
        assertThat(get("/api/v1/me/waitlists?userId=2", OWNER).getBody()).hasSize(1);
        assertThat(get("/api/v1/users/1/waitlists", ATTACKER).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void createsReservationForSessionUserOnly() {
        long slotId = newSlot();

        ResponseEntity<JsonNode> response = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/reservations?userId=1",
            ATTACKER,
            Map.of("userId", OWNER)
        );

        assertCreatedFor(response, ATTACKER);
        assertThat(owners("reservations")).containsExactly(ATTACKER);
    }

    @Test
    void createsHoldForSessionUserOnly() {
        long slotId = newSlot();

        ResponseEntity<JsonNode> response = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/holds?userId=1",
            ATTACKER,
            Map.of("userId", OWNER)
        );

        assertCreatedFor(response, ATTACKER);
        assertThat(get("/api/v1/me/holds/active", OWNER).getStatusCode())
            .isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void registersWaitlistForSessionUserOnly() {
        long slotId = fullSlot();

        ResponseEntity<JsonNode> response = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/waitlists?userId=1",
            ATTACKER,
            Map.of("userId", OWNER)
        );

        assertCreatedFor(response, ATTACKER);
        assertThat(owners("waitlists")).containsExactly(ATTACKER);
    }

    @Test
    void registersConditionForSessionUserOnly() {
        OffsetDateTime from = OffsetDateTime.now().plusYears(1);
        Map<String, Object> body = new HashMap<>();
        body.put("userId", OWNER);
        body.put("serviceName", "no-such-service");
        body.put("availableFrom", from.toString());
        body.put("availableUntil", from.plusHours(3).toString());

        ResponseEntity<JsonNode> response = send(
            HttpMethod.POST,
            "/api/v1/waitlists/conditions?userId=1",
            ATTACKER,
            body
        );

        assertCreatedFor(response, ATTACKER);
        assertThat(owners("waitlists")).containsExactly(ATTACKER);
    }

    @Test
    void rejectsCancelingAndReschedulingAnotherUsersReservation() {
        long slotId = newSlot();
        long targetSlotId = newSlot();
        long reservationId = reserve(slotId, OWNER).get("reservationId").asLong();

        ResponseEntity<JsonNode> cancel = send(
            HttpMethod.DELETE,
            "/api/v1/reservations/" + reservationId + "?userId=1",
            ATTACKER,
            null
        );
        ResponseEntity<JsonNode> reschedule = send(
            HttpMethod.PATCH,
            "/api/v1/reservations/" + reservationId + "/slot",
            ATTACKER,
            Map.of("targetSlotId", targetSlotId, "userId", OWNER)
        );

        assertOwnershipDenied(cancel);
        assertOwnershipDenied(reschedule);
        assertThat(jdbcTemplate.queryForMap(
            "SELECT slot_id, status FROM reservations WHERE id = ?",
            reservationId
        )).containsEntry("slot_id", slotId).containsEntry("status", "RESERVED");
    }

    @Test
    void rejectsConfirmingAndCancelingAnotherUsersHold() {
        long slotId = newSlot();
        String holdId = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/holds",
            OWNER,
            null
        ).getBody().get("holdId").asText();

        assertOwnershipDenied(send(
            HttpMethod.POST,
            "/api/v1/holds/" + holdId + "/confirm?userId=1",
            ATTACKER,
            Map.of("userId", OWNER)
        ));
        assertOwnershipDenied(send(
            HttpMethod.DELETE,
            "/api/v1/holds/" + holdId + "?userId=1",
            ATTACKER,
            null
        ));

        assertThat(owners("reservations")).isEmpty();
        assertThat(get("/api/v1/me/holds/active", OWNER).getStatusCode())
            .isEqualTo(HttpStatus.OK);
    }

    @Test
    void rejectsCancelingAnotherUsersWaitlist() {
        long slotId = fullSlot();
        long waitlistId = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/waitlists",
            OWNER,
            null
        ).getBody().get("waitlistId").asLong();

        assertOwnershipDenied(send(
            HttpMethod.DELETE,
            "/api/v1/waitlists/" + waitlistId + "?userId=1",
            ATTACKER,
            null
        ));

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM waitlists WHERE id = ?",
            String.class,
            waitlistId
        )).isEqualTo("WAITING");
    }

    private long newSlot() {
        OffsetDateTime startAt = OffsetDateTime.now().plusDays(10);
        return slotRepository.saveAndFlush(
            Slot.create("ownership-" + System.nanoTime(), startAt, startAt.plusHours(1), 1)
        ).getId();
    }

    private long fullSlot() {
        long slotId = newSlot();
        reserve(slotId, OTHER);
        return slotId;
    }

    private JsonNode reserve(long slotId, long userId) {
        ResponseEntity<JsonNode> response = send(
            HttpMethod.POST,
            "/api/v1/slots/" + slotId + "/reservations",
            userId,
            null
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private List<Long> owners(String table) {
        return jdbcTemplate.queryForList(
            "SELECT user_id FROM " + table + " WHERE user_id <> " + OTHER,
            Long.class
        );
    }

    private ResponseEntity<JsonNode> get(String path, long userId) {
        return send(HttpMethod.GET, path, userId, null);
    }

    private ResponseEntity<JsonNode> send(
        HttpMethod method,
        String path,
        long userId,
        Object body
    ) {
        return restTemplate.exchange(path, method, userEntity(userId, body), JsonNode.class);
    }

    private static void assertCreatedFor(ResponseEntity<JsonNode> response, long userId) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().get("userId").asLong()).isEqualTo(userId);
    }

    private static void assertOwnershipDenied(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().get("code").asText()).isEqualTo("USER_CONTEXT_MISMATCH");
    }
}
