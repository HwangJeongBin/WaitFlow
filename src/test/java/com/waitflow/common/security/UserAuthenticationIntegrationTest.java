package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.common.web.HttpRequestTraceFilter;
import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UserAuthenticationIntegrationTest {

    private static final String SESSION_COOKIE = "WAITFLOW_SESSION";
    private static final String CSRF_COOKIE = "XSRF-TOKEN";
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

    @Test
    void authenticatesExistingDemoUser() {
        Browser browser = new Browser();
        ResponseEntity<UserSessionResponse> login = browser.login(
            "user1",
            USER_PASSWORD,
            UserSessionResponse.class
        );
        browser.extraHeaders.set(HttpRequestTraceFilter.REQUEST_ID_HEADER, "user-session-test");
        ResponseEntity<UserSessionResponse> response =
            browser.get("/api/v1/user/session", UserSessionResponse.class);

        UserSessionResponse expected = new UserSessionResponse(1L, "User 1", "user1", "USER");
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody()).isEqualTo(expected);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .isEqualTo("user-session-test");
        assertThat(response.getBody()).isEqualTo(expected);
    }

    @Test
    void rejectsInvalidDemoUserCredentials() {
        Browser browser = new Browser();
        ResponseEntity<ErrorResponse> response =
            browser.login("user1", "wrong-password", ErrorResponse.class);

        assertError(response, HttpStatus.UNAUTHORIZED, "LOGIN_FAILED",
            "아이디 또는 비밀번호가 올바르지 않습니다.");
        assertGeneratedRequestId(response);
        assertThat(browser.cookies).doesNotContainKey(SESSION_COOKIE);
        assertUnauthenticated(browser);
    }

    @Test
    void failsLoginIdenticallyForUnknownAndExistingAccounts() {
        User withoutCredentials = userRepository.saveAndFlush(new User("No Credentials"));

        ResponseEntity<String> wrongPassword =
            new Browser().login("user1", "wrong-password", String.class);
        ResponseEntity<String> unknown =
            new Browser().login("nobody-here", "wrong-password", String.class);
        ResponseEntity<String> notReady = new Browser().login(
            "user" + withoutCredentials.getId(),
            "wrong-password",
            String.class
        );
        ResponseEntity<String> admin =
            new Browser().login("admin", ADMIN_PASSWORD, String.class);

        assertThat(wrongPassword.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        for (ResponseEntity<String> other : List.of(unknown, notReady, admin)) {
            assertThat(other.getStatusCode()).isEqualTo(wrongPassword.getStatusCode());
            assertThat(other.getBody()).isEqualTo(wrongPassword.getBody());
            assertThat(headerNames(other)).isEqualTo(headerNames(wrongPassword));
        }
    }

    @Test
    void issuesNewSessionIdAndCsrfTokenOnLogin() {
        Browser browser = new Browser();
        browser.login("user1", USER_PASSWORD, String.class);
        String firstSession = browser.cookies.get(SESSION_COOKIE);
        String firstCsrfToken = browser.cookies.get(CSRF_COOKIE);

        browser.login("user2", USER_PASSWORD, String.class);
        String secondSession = browser.cookies.get(SESSION_COOKIE);

        assertThat(firstSession).isNotBlank();
        assertThat(secondSession).isNotBlank().isNotEqualTo(firstSession);
        assertThat(browser.cookies.get(CSRF_COOKIE)).isNotBlank().isNotEqualTo(firstCsrfToken);
        assertThat(browser.get("/api/v1/user/session", UserSessionResponse.class).getBody())
            .extracting(UserSessionResponse::userId)
            .isEqualTo(2L);
        browser.cookies.put(SESSION_COOKIE, firstSession);
        assertUnauthenticated(browser);
    }

    @Test
    void ignoresSessionIdChosenBeforeLogin() {
        Browser browser = new Browser();
        browser.cookies.put(SESSION_COOKIE, "attacker-chosen-session");

        browser.login("user1", USER_PASSWORD, String.class);

        assertThat(browser.cookies.get(SESSION_COOKIE))
            .isNotBlank()
            .isNotEqualTo("attacker-chosen-session");
    }

    @Test
    void rejectsLoggedOutSession() {
        Browser browser = new Browser();
        browser.login("user1", USER_PASSWORD, String.class);
        String session = browser.cookies.get(SESSION_COOKIE);

        ResponseEntity<String> logout = browser.post("/api/v1/auth/logout", null, String.class);

        assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(browser.cookies).doesNotContainKey(SESSION_COOKIE);
        browser.cookies.put(SESSION_COOKIE, session);
        assertUnauthenticated(browser);
    }

    @Test
    void rejectsStateChangesWithoutValidCsrfToken() {
        Browser browser = new Browser();
        browser.login("user1", USER_PASSWORD, String.class);
        browser.sendCsrfHeader = false;

        List<ResponseEntity<ErrorResponse>> responses = Stream.of(
            Map.entry(HttpMethod.POST, "/api/v1/slots/1/reservations"),
            Map.entry(HttpMethod.POST, "/api/v1/slots/1/holds"),
            Map.entry(HttpMethod.POST, "/api/v1/slots/1/waitlists"),
            Map.entry(HttpMethod.POST, "/api/v1/waitlists/conditions"),
            Map.entry(HttpMethod.POST, "/api/v1/holds/any/confirm"),
            Map.entry(HttpMethod.DELETE, "/api/v1/holds/any"),
            Map.entry(HttpMethod.DELETE, "/api/v1/reservations/1"),
            Map.entry(HttpMethod.PATCH, "/api/v1/reservations/1/slot"),
            Map.entry(HttpMethod.DELETE, "/api/v1/waitlists/1"),
            Map.entry(HttpMethod.POST, "/api/v1/auth/login"),
            Map.entry(HttpMethod.POST, "/api/v1/auth/signup"),
            Map.entry(HttpMethod.POST, "/api/v1/auth/logout")
        ).map(call -> browser.send(
            call.getKey(),
            call.getValue(),
            Map.of(),
            ErrorResponse.class
        )).toList();

        assertThat(responses).allSatisfy(response -> assertError(
            response,
            HttpStatus.FORBIDDEN,
            "CSRF_TOKEN_INVALID",
            "보안 토큰이 없거나 만료되었습니다."
        ));
        browser.extraHeaders.set("X-XSRF-TOKEN", UUID.randomUUID().toString());
        assertThat(browser.post("/api/v1/auth/logout", null, String.class).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(browser.get("/api/v1/user/session", String.class).getStatusCode())
            .isEqualTo(HttpStatus.OK);
    }

    @Test
    void protectsSessionCookieAndMarksItSecureOnHttps() {
        String http = sessionCookie(new Browser());
        Browser httpsBrowser = new Browser();
        httpsBrowser.extraHeaders.set("X-Forwarded-Proto", "https");
        String https = sessionCookie(httpsBrowser);

        assertThat(http).contains("HttpOnly", "SameSite=Lax").doesNotContain("Secure");
        assertThat(https).contains("HttpOnly", "SameSite=Lax", "Secure");
    }

    @Test
    void deniesUserCredentialsOnAdminEndpoint() {
        Browser browser = new Browser();
        browser.login("user1", USER_PASSWORD, String.class);
        ResponseEntity<ErrorResponse> session =
            browser.get("/api/v1/admin/session", ErrorResponse.class);
        ResponseEntity<ErrorResponse> basic = restTemplate
            .withBasicAuth("user1", USER_PASSWORD)
            .getForEntity("/api/v1/admin/session", ErrorResponse.class);

        for (ResponseEntity<ErrorResponse> response : List.of(session, basic)) {
            assertError(response, HttpStatus.UNAUTHORIZED, "ADMIN_AUTHENTICATION_REQUIRED",
                "운영자 로그인이 필요합니다.");
            assertGeneratedRequestId(response);
        }
    }

    @Test
    void deniesAdminCredentialsOnUserEndpoint() {
        ResponseEntity<ErrorResponse> response = restTemplate
            .withBasicAuth("admin", ADMIN_PASSWORD)
            .getForEntity("/api/v1/user/session", ErrorResponse.class);

        assertError(response, HttpStatus.UNAUTHORIZED, "USER_AUTHENTICATION_REQUIRED",
            "사용자 로그인이 필요합니다.");
        assertGeneratedRequestId(response);
    }

    @Test
    void keepsAdminBasicAuthenticationWithoutSession() {
        ResponseEntity<String> response = restTemplate
            .withBasicAuth("admin", ADMIN_PASSWORD)
            .getForEntity("/api/v1/admin/session", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void noLongerAcceptsBasicAuthenticationForUserApi() {
        ResponseEntity<String> response = restTemplate
            .withBasicAuth("user1", USER_PASSWORD)
            .getForEntity("/api/v1/user/session", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void signsUpWithHashedPasswordAndLogsIn() {
        String password = UUID.randomUUID().toString();
        Browser browser = new Browser();

        ResponseEntity<String> signup = browser.signup("New-Member", password, " 새 회원 ");
        ResponseEntity<UserSessionResponse> login =
            browser.login("new-member", password, UserSessionResponse.class);

        assertThat(signup.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        User saved = userRepository.findByLoginId("new-member").orElseThrow();
        assertThat(saved.getPasswordHash()).startsWith("{bcrypt}").doesNotContain(password);
        assertThat(passwordEncoder.matches(password, saved.getPasswordHash())).isTrue();
        assertThat(login.getBody()).isEqualTo(
            new UserSessionResponse(saved.getId(), "새 회원", "new-member", "USER")
        );
    }

    @Test
    void rejectsUnavailableAndInvalidSignups() {
        String password = UUID.randomUUID().toString();
        Browser browser = new Browser();
        assertThat(browser.signup("duplicate", password, "처음").getStatusCode())
            .isEqualTo(HttpStatus.CREATED);
        long usersBefore = userRepository.count();

        assertThat(Stream.of("DUPLICATE", "admin", "user1", "user999")
            .map(username -> browser.signup(username, password, "다음").getStatusCode()))
            .containsOnly(HttpStatus.CONFLICT);
        assertThat(Stream.of("abc", "a b c d", "한글아이디")
            .map(username -> browser.signup(username, password, "다음").getStatusCode()))
            .containsOnly(HttpStatus.BAD_REQUEST);
        assertThat(Stream.of("short", "가".repeat(25))
            .map(invalid -> browser.signup("valid-name", invalid, "다음").getStatusCode()))
            .containsOnly(HttpStatus.BAD_REQUEST);
        assertThat(userRepository.count()).isEqualTo(usersBefore);
    }

    private String sessionCookie(Browser browser) {
        return browser.login("user1", USER_PASSWORD, String.class)
            .getHeaders()
            .get(HttpHeaders.SET_COOKIE)
            .stream()
            .filter(cookie -> cookie.startsWith(SESSION_COOKIE + "="))
            .findFirst()
            .orElseThrow();
    }

    private static List<String> headerNames(ResponseEntity<?> response) {
        return response.getHeaders().keySet().stream().map(String::toLowerCase).sorted().toList();
    }

    private static void assertUnauthenticated(Browser browser) {
        ResponseEntity<ErrorResponse> response =
            browser.get("/api/v1/user/session", ErrorResponse.class);
        assertError(response, HttpStatus.UNAUTHORIZED, "USER_AUTHENTICATION_REQUIRED",
            "사용자 로그인이 필요합니다.");
    }

    private static void assertError(
        ResponseEntity<ErrorResponse> response,
        HttpStatus status,
        String code,
        String message
    ) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody()).isEqualTo(new ErrorResponse(code, message));
    }

    private static void assertGeneratedRequestId(ResponseEntity<?> response) {
        assertThat(response.getHeaders().getFirst(HttpRequestTraceFilter.REQUEST_ID_HEADER))
            .matches("[0-9a-f-]{36}");
    }

    /** Browser처럼 Cookie를 보관하고 CSRF Token을 Header로 되돌려 보낸다. */
    private final class Browser {

        private final Map<String, String> cookies = new HashMap<>();
        private final HttpHeaders extraHeaders = new HttpHeaders();
        private boolean sendCsrfHeader = true;

        private <T> ResponseEntity<T> login(String username, String password, Class<T> type) {
            get("/api/v1/auth/csrf", String.class);
            return post(
                "/api/v1/auth/login",
                Map.of("username", username, "password", password),
                type
            );
        }

        private ResponseEntity<String> signup(String username, String password, String name) {
            get("/api/v1/auth/csrf", String.class);
            return post(
                "/api/v1/auth/signup",
                Map.of("username", username, "password", password, "name", name),
                String.class
            );
        }

        private <T> ResponseEntity<T> get(String path, Class<T> type) {
            return send(HttpMethod.GET, path, null, type);
        }

        private <T> ResponseEntity<T> post(String path, Object body, Class<T> type) {
            return send(HttpMethod.POST, path, body, type);
        }

        private <T> ResponseEntity<T> send(
            HttpMethod method,
            String path,
            Object body,
            Class<T> type
        ) {
            HttpHeaders headers = new HttpHeaders();
            headers.addAll(extraHeaders);
            cookies.forEach((name, value) -> headers.add(HttpHeaders.COOKIE, name + "=" + value));
            if (sendCsrfHeader && cookies.containsKey(CSRF_COOKIE)) {
                headers.set("X-XSRF-TOKEN", cookies.get(CSRF_COOKIE));
            }
            ResponseEntity<T> response = restTemplate.exchange(
                path,
                method,
                new HttpEntity<>(body, headers),
                type
            );
            response.getHeaders().getOrDefault(HttpHeaders.SET_COOKIE, List.of())
                .forEach(this::store);
            return response;
        }

        private void store(String setCookie) {
            String[] pair = setCookie.split(";", 2)[0].split("=", 2);
            if (pair[1].isEmpty()) {
                cookies.remove(pair[0]);
            } else {
                cookies.put(pair[0], pair[1]);
            }
        }
    }
}
