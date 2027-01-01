package com.waitflow.common.security;

import java.util.Map;
import java.util.UUID;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

/** 접속 IP를 X-Forwarded-For로 지정해 로그인 요청을 보낸다. */
final class LoginRequests {

    private final TestRestTemplate restTemplate;

    LoginRequests(TestRestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    ResponseEntity<String> user(String forwardedFor, String username, String password) {
        String csrfToken = UUID.randomUUID().toString();
        HttpHeaders headers = headers(forwardedFor);
        headers.set(HttpHeaders.COOKIE, "XSRF-TOKEN=" + csrfToken);
        headers.set("X-XSRF-TOKEN", csrfToken);
        return restTemplate.exchange(
            "/api/v1/auth/login",
            HttpMethod.POST,
            new HttpEntity<>(Map.of("username", username, "password", password), headers),
            String.class
        );
    }

    ResponseEntity<String> admin(String forwardedFor, String username, String password) {
        HttpHeaders headers = headers(forwardedFor);
        headers.setBasicAuth(username, password);
        return restTemplate.exchange(
            "/api/v1/admin/session",
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class
        );
    }

    private static HttpHeaders headers(String forwardedFor) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Forwarded-For", forwardedFor);
        return headers;
    }
}
