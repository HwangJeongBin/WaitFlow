package com.waitflow.slot.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.dto.AdminAuditLogResponse;
import com.waitflow.audit.repository.AdminAuditLogRepository;
import com.waitflow.common.response.ErrorResponse;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.domain.SlotStatus;
import com.waitflow.slot.dto.SlotCapacityUpdateRequest;
import com.waitflow.slot.dto.SlotCreateRequest;
import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.dto.SlotStatusUpdateRequest;
import com.waitflow.slot.repository.SlotRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SlotAdminControllerIntegrationTest {

    private static final String ADMIN_USERNAME = "admin";
    private static final String ADMIN_PASSWORD = "waitflow-admin";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private SlotRepository slotRepository;

    @Autowired
    private AdminAuditLogRepository auditLogRepository;

    @Test
    void createsUpdatesAndClosesSlot() {
        OffsetDateTime startAt = OffsetDateTime.now(ZoneOffset.UTC)
            .plusDays(30)
            .withNano(0);
        SlotCreateRequest createRequest = new SlotCreateRequest(
            "Detailing",
            startAt,
            startAt.plusHours(2),
            4
        );

        ResponseEntity<SlotResponse> created = adminRestTemplate().postForEntity(
            "/api/v1/admin/slots",
            createRequest,
            SlotResponse.class
        );

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        long slotId = created.getBody().slotId();
        assertThat(created.getBody().status()).isEqualTo(SlotStatus.OPEN);

        ResponseEntity<SlotResponse> capacityUpdated = exchange(
            slotId,
            "capacity",
            new SlotCapacityUpdateRequest(6),
            SlotResponse.class
        );
        assertThat(capacityUpdated.getBody()).isNotNull();
        assertThat(capacityUpdated.getBody().capacity()).isEqualTo(6);

        ResponseEntity<SlotResponse> closed = exchange(
            slotId,
            "status",
            new SlotStatusUpdateRequest(SlotStatus.CLOSED),
            SlotResponse.class
        );
        assertThat(closed.getBody()).isNotNull();
        assertThat(closed.getBody().status()).isEqualTo(SlotStatus.CLOSED);
        assertThat(closed.getBody().available()).isFalse();

        ResponseEntity<AdminAuditLogResponse[]> auditLogs = adminRestTemplate()
            .getForEntity("/api/v1/admin/audit-logs", AdminAuditLogResponse[].class);
        assertThat(auditLogs.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(auditLogs.getBody()).isNotNull();
        assertThat(auditLogs.getBody()).extracting(AdminAuditLogResponse::action)
            .containsExactly(
                AdminAuditAction.SLOT_STATUS_UPDATED,
                AdminAuditAction.SLOT_CAPACITY_UPDATED,
                AdminAuditAction.SLOT_CREATED
            );
        assertThat(auditLogs.getBody()).allSatisfy(log -> {
            assertThat(log.actorUsername()).isEqualTo(ADMIN_USERNAME);
            assertThat(log.targetType()).isEqualTo("SLOT");
            assertThat(log.targetId()).isEqualTo(slotId);
        });
    }

    @Test
    void rejectsUnauthenticatedAdminRequest() {
        ResponseEntity<ErrorResponse> response = restTemplate.getForEntity(
            "/api/v1/admin/session",
            ErrorResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(
            "ADMIN_AUTHENTICATION_REQUIRED",
            "운영자 로그인이 필요합니다."
        ));
    }

    @Test
    void rejectsCapacityBelowExistingReservations() {
        OffsetDateTime startAt = OffsetDateTime.now(ZoneOffset.UTC)
            .plusDays(60)
            .withNano(0);
        Slot slot = Slot.create("Reserved Detail", startAt, startAt.plusHours(1), 3);
        slot.reserve();
        slot.reserve();
        slot = slotRepository.saveAndFlush(slot);
        long auditLogsBefore = auditLogRepository.count();

        ResponseEntity<ErrorResponse> response = exchange(
            slot.getId(),
            "capacity",
            new SlotCapacityUpdateRequest(1),
            ErrorResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(
            "SLOT_CAPACITY_BELOW_RESERVED",
            "정원을 현재 예약 인원보다 작게 변경할 수 없습니다."
        ));
        assertThat(auditLogRepository.count()).isEqualTo(auditLogsBefore);
    }

    private <T> ResponseEntity<T> exchange(
        long slotId,
        String action,
        Object request,
        Class<T> responseType
    ) {
        return adminRestTemplate().exchange(
            "/api/v1/admin/slots/{slotId}/{action}",
            HttpMethod.PATCH,
            new HttpEntity<>(request),
            responseType,
            slotId,
            action
        );
    }

    private TestRestTemplate adminRestTemplate() {
        return restTemplate.withBasicAuth(ADMIN_USERNAME, ADMIN_PASSWORD);
    }
}
