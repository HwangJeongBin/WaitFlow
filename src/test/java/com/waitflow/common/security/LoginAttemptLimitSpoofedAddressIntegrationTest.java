package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 신뢰하지 않는 주소에서 Backend로 직접 접속하며 X-Forwarded-For를 매번 바꾸는 상황이다. */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.tomcat.remoteip.internal-proxies=192[.]0[.]2[.]1"
)
class LoginAttemptLimitSpoofedAddressIntegrationTest {

    private static final String USER_PASSWORD = UUID.randomUUID().toString();
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void credentials(DynamicPropertyRegistry registry) {
        registry.add("waitflow.demo.user-password", () -> USER_PASSWORD);
        registry.add("waitflow.admin.username", () -> "admin");
        registry.add("waitflow.admin.password", () -> ADMIN_PASSWORD);
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void changingForwardedAddressDoesNotBypassLimit() {
        LoginRequests login = new LoginRequests(restTemplate);

        for (int index = 0; index < 10; index++) {
            HttpStatus expected =
                index < 5 ? HttpStatus.UNAUTHORIZED : HttpStatus.TOO_MANY_REQUESTS;
            String spoofed = "203.0.113." + index;
            assertThat(login.user(spoofed, "user1", "wrong").getStatusCode())
                .isEqualTo(expected);
            assertThat(login.admin(spoofed, "admin", "wrong").getStatusCode())
                .isEqualTo(expected);
        }
        assertThat(login.user("203.0.113.99", "user1", USER_PASSWORD).getStatusCode())
            .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }
}
