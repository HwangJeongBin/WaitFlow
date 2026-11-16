package com.waitflow.waitlist.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.repository.AdminAuditLogRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.domain.WaitlistType;
import com.waitflow.waitlist.dto.AdminWaitlistResponse;
import com.waitflow.waitlist.repository.WaitlistRepository;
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
class AdminWaitlistControllerIntegrationTest {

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
    private WaitlistRepository waitlistRepository;

    @Autowired
    private AdminAuditLogRepository auditLogRepository;

    @Test
    void listsWaitlistWithCustomerAndCancelsActiveEntry() {
        User user = userRepository.saveAndFlush(new User("대기 테스트 고객"));
        OffsetDateTime startAt = OffsetDateTime.now(ZoneOffset.UTC)
            .plusDays(25)
            .withNano(0);
        Slot slot = Slot.create("Waitlist Detail", startAt, startAt.plusHours(1), 1);
        slot.reserve();
        slot = slotRepository.saveAndFlush(slot);
        Waitlist waitlist = waitlistRepository.saveAndFlush(
            Waitlist.create(user.getId(), slot.getId())
        );

        ResponseEntity<AdminWaitlistResponse[]> listed = adminRestTemplate()
            .getForEntity("/api/v1/admin/waitlists", AdminWaitlistResponse[].class);

        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).isNotNull();
        assertThat(listed.getBody()).anySatisfy(item -> {
            assertThat(item.waitlistId()).isEqualTo(waitlist.getId());
            assertThat(item.userName()).isEqualTo("대기 테스트 고객");
            assertThat(item.type()).isEqualTo(WaitlistType.SLOT);
            assertThat(item.serviceName()).isEqualTo("Waitlist Detail");
            assertThat(item.status()).isEqualTo(WaitlistStatus.WAITING);
        });

        ResponseEntity<Void> canceled = adminRestTemplate().exchange(
            "/api/v1/admin/waitlists/{waitlistId}",
            HttpMethod.DELETE,
            null,
            Void.class,
            waitlist.getId()
        );

        assertThat(canceled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(waitlistRepository.findById(waitlist.getId()))
            .get()
            .extracting(Waitlist::getStatus)
            .isEqualTo(WaitlistStatus.CANCELED);
        assertThat(auditLogRepository.findAll()).singleElement().satisfies(log -> {
            assertThat(log.getActorUsername()).isEqualTo("admin");
            assertThat(log.getAction()).isEqualTo(AdminAuditAction.WAITLIST_CANCELED);
            assertThat(log.getTargetType()).isEqualTo("WAITLIST");
            assertThat(log.getTargetId()).isEqualTo(waitlist.getId());
        });
    }

    @Test
    void rejectsWaitlistLookupWithoutAdminAuthentication() {
        ResponseEntity<String> response = restTemplate.getForEntity(
            "/api/v1/admin/waitlists",
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private TestRestTemplate adminRestTemplate() {
        return restTemplate.withBasicAuth("admin", "waitflow-admin");
    }
}
