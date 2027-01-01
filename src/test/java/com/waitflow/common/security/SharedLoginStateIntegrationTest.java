package com.waitflow.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.WaitflowApplication;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.util.DefaultUriBuilderFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 같은 Database를 쓰는 서버 두 대를 띄워 로그인 상태가 공유되는지 확인한다. Redis는 띄우지 않는다. */
@Testcontainers
class SharedLoginStateIntegrationTest {

    private static final String USER_PASSWORD = UUID.randomUUID().toString();

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    private static ConfigurableApplicationContext first;
    private static ConfigurableApplicationContext second;

    @BeforeAll
    static void startServers() {
        first = start();
        second = start();
    }

    @AfterAll
    static void stopServers() {
        for (ConfigurableApplicationContext server : new ConfigurableApplicationContext[] {
            first, second
        }) {
            if (server != null) {
                server.close();
            }
        }
    }

    @Test
    void loginOnOneServerWorksOnAnotherAndLogoutEndsBoth() {
        ResponseEntity<String> login =
            new LoginRequests(rest(first)).user("198.51.100.1", "user1", USER_PASSWORD);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String setCookie = login.getHeaders().get(HttpHeaders.SET_COOKIE).stream()
            .filter(cookie -> cookie.startsWith("WAITFLOW_SESSION=")).findFirst().orElseThrow();
        assertThat(setCookie).contains("HttpOnly", "SameSite=Lax", "Path=/");
        String session = setCookie.split(";", 2)[0];

        assertThat(me(first, session)).isEqualTo(HttpStatus.OK);
        assertThat(me(second, session)).isEqualTo(HttpStatus.OK);

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, session + "; XSRF-TOKEN=token");
        headers.set("X-XSRF-TOKEN", "token");
        assertThat(rest(second).exchange(
            "/api/v1/auth/logout", HttpMethod.POST, new HttpEntity<>(headers), String.class
        ).getStatusCode().is2xxSuccessful()).isTrue();

        assertThat(me(first, session)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(me(second, session)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void storedSessionHasNoPasswordAndKeepsConfiguredTimeout() {
        new LoginRequests(rest(first)).user("198.51.100.2", "user2", USER_PASSWORD);

        JdbcTemplate jdbc = first.getBean(JdbcTemplate.class);
        assertThat(jdbc.queryForObject(
            "SELECT min(max_inactive_interval) FROM spring_session", Integer.class
        )).isEqualTo(1_800);
        String hash = jdbc.queryForObject(
            "SELECT password_hash FROM users WHERE login_id = 'user2'", String.class
        );
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM spring_session_attributes
            WHERE position(convert_to(?, 'UTF8') IN attribute_bytes) > 0
               OR position(convert_to(?, 'UTF8') IN attribute_bytes) > 0
            """, Integer.class, hash, USER_PASSWORD)).isZero();
    }

    @Test
    void unreadableSessionMeansLoggedOutInsteadOfServerError() {
        ResponseEntity<String> login =
            new LoginRequests(rest(first)).user("198.51.100.3", "user3", USER_PASSWORD);
        String session = login.getHeaders().get(HttpHeaders.SET_COOKIE).stream()
            .filter(cookie -> cookie.startsWith("WAITFLOW_SESSION=")).findFirst().orElseThrow()
            .split(";", 2)[0];
        first.getBean(JdbcTemplate.class).update("""
            UPDATE spring_session_attributes SET attribute_bytes = '\\x00'
            WHERE session_primary_id = (
                SELECT primary_id FROM spring_session ORDER BY creation_time DESC LIMIT 1)
            """);

        assertThat(me(second, session)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void failuresOnBothServersShareOneLimit() {
        int checked = 0;
        for (int index = 0; index < 12; index++) {
            HttpStatusCode status = new LoginRequests(rest(index % 2 == 0 ? first : second))
                .user("198.51.100.4", "user4", "wrong").getStatusCode();
            checked += status.equals(HttpStatus.UNAUTHORIZED) ? 1 : 0;
        }

        assertThat(checked).isEqualTo(5);
    }

    private static HttpStatusCode me(ConfigurableApplicationContext server, String session) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, session);
        return rest(server).exchange(
            "/api/v1/user/session", HttpMethod.GET, new HttpEntity<>(headers), String.class
        ).getStatusCode();
    }

    private static TestRestTemplate rest(ConfigurableApplicationContext server) {
        int port = ((ServletWebServerApplicationContext) server).getWebServer().getPort();
        TestRestTemplate rest = new TestRestTemplate();
        rest.setUriTemplateHandler(new DefaultUriBuilderFactory(
            "http://localhost:" + port
        ));
        return rest;
    }

    private static ConfigurableApplicationContext start() {
        return SpringApplication.run(
            WaitflowApplication.class,
            "--server.port=0",
            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
            "--spring.datasource.username=" + POSTGRES.getUsername(),
            "--spring.datasource.password=" + POSTGRES.getPassword(),
            "--waitflow.demo.user-password=" + USER_PASSWORD
        );
    }
}
