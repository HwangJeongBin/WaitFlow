package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 테스트 요청은 신뢰하는 loopback에서 오므로 X-Forwarded-For가 접속 IP가 된다. nginx가 실제 접속
 * 주소를 전달하는 상황과 같다. 테스트마다 다른 IP를 사용해 횟수가 섞이지 않게 한다.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoginAttemptLimitIntegrationTest {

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

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MeterRegistry meterRegistry;

    private LoginRequests login;

    @BeforeEach
    void setUp() {
        login = new LoginRequests(restTemplate);
    }

    @Test
    void blocksUserLoginEvenWithCorrectPasswordAndTellsWhenToRetry() {
        String address = "198.51.100.1";
        for (int index = 0; index < 5; index++) {
            assertThat(login.user(address, "user1", "wrong").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        }

        ResponseEntity<String> wrong = login.user(address, "user1", "wrong");
        ResponseEntity<String> correct = login.user(address, "user1", USER_PASSWORD);

        assertBlocked(wrong);
        assertBlocked(correct);
        assertThat(correct.getBody()).isEqualTo(wrong.getBody());
        assertThat(correct.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void blocksAdminBasicAuthenticationEvenWithCorrectPassword() {
        String address = "198.51.100.2";
        for (int index = 0; index < 5; index++) {
            assertThat(login.admin(address, "admin", "wrong").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        }

        assertBlocked(login.admin(address, "admin", "wrong"));
        assertBlocked(login.admin(address, "admin", ADMIN_PASSWORD));
        assertThat(login.admin("198.51.100.3", "admin", ADMIN_PASSWORD).getStatusCode())
            .isEqualTo(HttpStatus.OK);
    }

    @Test
    void attackerCannotLockVictimOutFromAnotherAddress() {
        for (int index = 0; index < 20; index++) {
            login.user("198.51.100.4", "user2", "wrong");
        }

        assertBlocked(login.user("198.51.100.4", "user2", USER_PASSWORD));
        assertThat(login.user("198.51.100.5", "user2", USER_PASSWORD).getStatusCode())
            .isEqualTo(HttpStatus.OK);
    }

    @Test
    void respondsIdenticallyForUnknownAndExistingAccounts() {
        for (int index = 0; index < 7; index++) {
            ResponseEntity<String> existing = login.user("198.51.100.6", "user3", "wrong");
            ResponseEntity<String> unknown = login.user("198.51.100.7", "nobody-here", "wrong");

            assertThat(existing.getStatusCode())
                .isEqualTo(index < 5 ? HttpStatus.UNAUTHORIZED : HttpStatus.TOO_MANY_REQUESTS);
            assertThat(unknown.getStatusCode()).isEqualTo(existing.getStatusCode());
            assertThat(unknown.getBody()).isEqualTo(existing.getBody());
            assertThat(headerNames(unknown)).isEqualTo(headerNames(existing));
        }
    }

    @Test
    void concurrentWrongPasswordsReachPasswordCheckAtMostFiveTimes() throws Exception {
        double checkedBefore = attempts("user", "failure");

        List<ResponseEntity<String>> responses = sendTogether(
            40,
            index -> login.user("198.51.100.8", "user4", "wrong-" + index)
        );

        assertThat(responses).filteredOn(response ->
            response.getStatusCode() == HttpStatus.UNAUTHORIZED).hasSize(5);
        assertThat(responses).filteredOn(response ->
            response.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS).hasSize(35);
        assertThat(attempts("user", "failure") - checkedBefore).isEqualTo(5);
    }

    @Test
    void concurrentAdminRequestsWithCorrectPasswordAllSucceed() throws Exception {
        List<ResponseEntity<String>> responses = sendTogether(
            20,
            index -> login.admin("198.51.100.9", "admin", ADMIN_PASSWORD)
        );

        assertThat(responses).allSatisfy(response ->
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK));
    }

    @Test
    void hundredUsersLogInFromOneAddress() {
        String hash = passwordEncoder.encode(USER_PASSWORD);
        userRepository.saveAllAndFlush(IntStream.range(0, 100)
            .mapToObj(index -> User.register("Shared " + index, "shared-" + index, hash))
            .toList());

        assertThat(IntStream.range(0, 100).mapToObj(index ->
            login.user("198.51.100.10", "shared-" + index, USER_PASSWORD).getStatusCode()))
            .hasSize(100)
            .containsOnly(HttpStatus.OK);
    }

    @Test
    void neverLogsPasswordOrLoginId(CapturedOutput output) {
        String password = "secret-" + UUID.randomUUID();
        for (int index = 0; index < 7; index++) {
            login.user("198.51.100.11", "log-check-user", password);
            login.admin("198.51.100.11", "log-check-admin", password);
        }

        assertThat(output)
            .contains("Login attempts limited: scope=USER", "Login attempts limited: scope=ADMIN")
            .contains("198.51.100.11")
            .doesNotContain(password, "log-check-user", "log-check-admin");
    }

    @Test
    void recordsBlockedAttemptsAsMetric() {
        double before = attempts("user", "blocked");
        for (int index = 0; index < 8; index++) {
            login.user("198.51.100.12", "user5", "wrong");
        }

        assertThat(attempts("user", "blocked") - before).isEqualTo(3);
    }

    private double attempts(String scope, String outcome) {
        return meterRegistry
            .counter("waitflow.login.attempts", "scope", scope, "outcome", outcome)
            .count();
    }

    private static List<ResponseEntity<String>> sendTogether(
        int count,
        java.util.function.IntFunction<ResponseEntity<String>> request
    ) throws Exception {
        List<Callable<ResponseEntity<String>>> calls = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            int current = index;
            calls.add(() -> request.apply(current));
        }
        List<ResponseEntity<String>> responses = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(count)) {
            for (Future<ResponseEntity<String>> future : executor.invokeAll(calls)) {
                responses.add(future.get());
            }
        }
        return responses;
    }

    private static List<String> headerNames(ResponseEntity<?> response) {
        return response.getHeaders().keySet().stream().map(String::toLowerCase).sorted().toList();
    }

    private static void assertBlocked(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getBody()).contains("TOO_MANY_LOGIN_ATTEMPTS");
        assertThat(Long.parseLong(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)))
            .isBetween(1L, 600L);
    }
}
