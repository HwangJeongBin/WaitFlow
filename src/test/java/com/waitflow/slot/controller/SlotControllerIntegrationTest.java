package com.waitflow.slot.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.slot.dto.SlotResponse;
import java.util.Comparator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SlotControllerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void getsSlotsOrderedByStartTime() {
        ResponseEntity<SlotResponse[]> response = restTemplate.getForEntity(
            "/api/v1/slots",
            SlotResponse[].class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody()).hasSizeGreaterThan(3);
        assertThat(response.getBody())
            .isSortedAccordingTo(Comparator.comparing(SlotResponse::startAt));
        assertThat(response.getBody())
            .extracting(SlotResponse::slotId)
            .startsWith(1L, 2L, 3L);
    }

    @Test
    void getsSeededSlot() {
        ResponseEntity<SlotResponse> response = restTemplate.getForEntity(
            "/api/v1/slots/1",
            SlotResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().slotId()).isEqualTo(1L);
        assertThat(response.getBody().serviceName()).isEqualTo("Premium Wash");
        assertThat(response.getBody().capacity()).isEqualTo(1);
        assertThat(response.getBody().remainingCapacity()).isEqualTo(1);
        assertThat(response.getBody().available()).isTrue();
    }

    @Test
    void returnsNotFoundForUnknownSlot() {
        ResponseEntity<ErrorResponse> response = restTemplate.getForEntity(
            "/api/v1/slots/999999",
            ErrorResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isEqualTo(
            new ErrorResponse("SLOT_NOT_FOUND", "예약 슬롯을 찾을 수 없습니다.")
        );
    }
}

