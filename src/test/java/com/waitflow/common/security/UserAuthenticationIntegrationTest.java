package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.common.web.HttpRequestTraceFilter;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UserAuthenticationIntegrationTest {

    private static final String USER_PASSWORD = "waitflow-user";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void authenticatesExistingDemoUser() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpRequestTraceFilter.REQUEST_ID_HEADER, "user-session-test");
        ResponseEntity<UserSessionResponse> response = restTemplate
            .withBasicAuth("user1", USER_PASSWORD)
            .exchange(
                "/api/v1/user/session",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                UserSessionResponse.class
            );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .isEqualTo("user-session-test");
        assertThat(response.getBody()).isEqualTo(new UserSessionResponse(
            1L,
            "User 1",
            "user1",
            "USER"
        ));
    }

    @Test
    void rejectsInvalidDemoUserCredentials() {
        ResponseEntity<ErrorResponse> response = restTemplate
            .withBasicAuth("user1", "wrong-password")
            .getForEntity("/api/v1/user/session", ErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(
            "USER_AUTHENTICATION_REQUIRED",
            "사용자 로그인이 필요합니다."
        ));
        assertGeneratedRequestId(response);
    }

    @Test
    void deniesUserCredentialsOnAdminEndpoint() {
        ResponseEntity<ErrorResponse> response = restTemplate
            .withBasicAuth("user1", USER_PASSWORD)
            .getForEntity("/api/v1/admin/session", ErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(
            "ADMIN_ACCESS_DENIED",
            "운영 권한이 없습니다."
        ));
        assertGeneratedRequestId(response);
    }

    @Test
    void deniesAdminCredentialsOnUserEndpoint() {
        ResponseEntity<ErrorResponse> response = restTemplate
            .withBasicAuth("admin", "waitflow-admin")
            .getForEntity("/api/v1/user/session", ErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(
            "USER_ACCESS_DENIED",
            "사용자 권한이 없습니다."
        ));
        assertGeneratedRequestId(response);
    }

    private void assertGeneratedRequestId(ResponseEntity<?> response) {
        assertThat(response.getHeaders().getFirst(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .matches("[0-9a-f-]{36}");
    }
}
