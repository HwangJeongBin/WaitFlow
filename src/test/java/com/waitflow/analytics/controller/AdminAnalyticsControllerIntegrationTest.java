package com.waitflow.analytics.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.analytics.dto.AdminAnalyticsResponse;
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
class AdminAnalyticsControllerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void returnsOperationalSummaryToAuthenticatedAdmin() {
        ResponseEntity<AdminAnalyticsResponse> response = restTemplate
            .withBasicAuth("admin", "waitflow-admin")
            .getForEntity("/api/v1/admin/analytics", AdminAnalyticsResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().generatedAt()).isNotNull();
        assertThat(response.getBody().occupancyRate()).isBetween(0.0, 100.0);
        assertThat(response.getBody().waitlistConversionRate()).isBetween(0.0, 100.0);
    }

    @Test
    void rejectsOperationalSummaryWithoutAdminAuthentication() {
        ResponseEntity<String> response = restTemplate.getForEntity(
            "/api/v1/admin/analytics",
            String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
