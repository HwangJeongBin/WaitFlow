package com.waitflow.reservation.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.repository.AdminAuditLogRepository;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.AdminReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminReservationControllerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private AdminAuditLogRepository auditLogRepository;

    @Test
    void listsReservationWithCustomerAndCancelsThroughExistingPolicy() {
        User user = userRepository.saveAndFlush(new User("운영 테스트 고객"));
        OffsetDateTime startAt = OffsetDateTime.now(ZoneOffset.UTC)
            .plusDays(20)
            .withNano(0);
        Slot slot = Slot.create("Admin Detail", startAt, startAt.plusHours(1), 2);
        slot.reserve();
        slot = slotRepository.saveAndFlush(slot);
        Reservation reservation = reservationRepository.saveAndFlush(
            Reservation.create(user.getId(), slot.getId())
        );

        ResponseEntity<AdminReservationResponse[]> listed = adminRestTemplate()
            .getForEntity("/api/v1/admin/reservations", AdminReservationResponse[].class);

        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).isNotNull();
        assertThat(listed.getBody()).anySatisfy(item -> {
            assertThat(item.reservationId()).isEqualTo(reservation.getId());
            assertThat(item.userName()).isEqualTo("운영 테스트 고객");
            assertThat(item.serviceName()).isEqualTo("Admin Detail");
            assertThat(item.status()).isEqualTo(ReservationStatus.RESERVED);
        });

        ResponseEntity<Void> canceled = adminRestTemplate().exchange(
            "/api/v1/admin/reservations/{reservationId}",
            HttpMethod.DELETE,
            null,
            Void.class,
            reservation.getId()
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(reservationRepository.findById(reservation.getId()))
            .get()
            .extracting(Reservation::getStatus)
            .isEqualTo(ReservationStatus.CANCELED);
        assertThat(slotRepository.findById(slot.getId()))
            .get()
            .extracting(Slot::getRemainingCapacity)
            .isEqualTo(2);
        assertThat(auditLogRepository.findAll()).singleElement().satisfies(log -> {
            assertThat(log.getActorUsername()).isEqualTo("admin");
            assertThat(log.getAction()).isEqualTo(AdminAuditAction.RESERVATION_CANCELED);
            assertThat(log.getTargetType()).isEqualTo("RESERVATION");
            assertThat(log.getTargetId()).isEqualTo(reservation.getId());
        });
    }

    @Test
    void rejectsReservationLookupWithoutAdminAuthentication() {
        ResponseEntity<String> response = restTemplate.getForEntity(
            "/api/v1/admin/reservations",
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private TestRestTemplate adminRestTemplate() {
        return restTemplate.withBasicAuth("admin", "waitflow-admin");
    }
}
