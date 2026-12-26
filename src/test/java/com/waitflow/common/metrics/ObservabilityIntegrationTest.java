package com.waitflow.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static com.waitflow.support.UserApiTestRequest.userEntity;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(statements = {
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM reservations",
    "UPDATE slots SET reserved_count = 0"
})
class ObservabilityIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void exposesPrometheusMetricsForReservationOutcomes() {
        ResponseEntity<ReservationResponse> created = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(1L, new ReservationCreateRequest(null)),
            ReservationResponse.class
        );
        ResponseEntity<ErrorResponse> rejected = restTemplate.exchange(
            "/api/v1/slots/1/reservations",
            HttpMethod.POST,
            userEntity(2L, new ReservationCreateRequest(null)),
            ErrorResponse.class
        );

        ResponseEntity<String> actuatorLinks = restTemplate.getForEntity(
            "/actuator",
            String.class
        );
        ResponseEntity<String> metrics = restTemplate.getForEntity(
            "/actuator/prometheus",
            String.class
        );

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(actuatorLinks.getBody())
            .contains("prometheus")
            .doesNotContain("notificationdlq");
        assertThat(metrics.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(metrics.getBody())
            .contains("http_server_requests_seconds_count")
            .contains("waitflow_reservation_creation_total")
            .contains("outcome=\"created\"")
            .contains("outcome=\"rejected\"")
            .contains("reason=\"slot_full\"");
    }
}
