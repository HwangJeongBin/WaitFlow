package com.waitflow.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * {@link UserApiTestRequest}가 표시한 사용자로 실제 로그인 API를 호출하고, 받은 Session을
 * 요청에 붙인다. 인증을 우회하지 않으므로 기존 통합 테스트가 새 로그인 경로를 그대로 지난다.
 */
@Component
class UserSessionTestLogin implements RestTemplateCustomizer {

    private static final String SESSION_COOKIE = "WAITFLOW_SESSION";
    private static final String CSRF_COOKIE = "XSRF-TOKEN";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String PASSWORD_HASH =
        "{bcrypt}" + new BCryptPasswordEncoder(4).encode(PASSWORD);

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final Map<Long, Map<String, String>> sessions = new ConcurrentHashMap<>();
    private final ObjectProvider<JdbcTemplate> jdbcTemplate;
    private final ObjectMapper objectMapper;

    UserSessionTestLogin(ObjectProvider<JdbcTemplate> jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void customize(RestTemplate restTemplate) {
        restTemplate.getInterceptors().add(this::attachSession);
    }

    private ClientHttpResponse attachSession(
        org.springframework.http.HttpRequest request,
        byte[] body,
        ClientHttpRequestExecution execution
    ) throws IOException {
        String userId = request.getHeaders().getFirst(UserApiTestRequest.TEST_USER_HEADER);
        if (userId != null) {
            Map<String, String> cookies = sessions.computeIfAbsent(
                Long.valueOf(userId),
                id -> login(id, request.getURI())
            );
            HttpHeaders headers = request.getHeaders();
            headers.remove(UserApiTestRequest.TEST_USER_HEADER);
            headers.set(HttpHeaders.COOKIE, cookieHeader(cookies));
            headers.set(CSRF_HEADER, cookies.get(CSRF_COOKIE));
        }
        return execution.execute(request, body);
    }

    private Map<String, String> login(long userId, URI requestUri) {
        String loginId = "user" + userId;
        int updated = jdbcTemplate.getObject().update(
            "UPDATE users SET login_id = ?, password_hash = ? WHERE id = ?",
            loginId,
            PASSWORD_HASH,
            userId
        );
        try {
            Map<String, String> cookies = new HashMap<>();
            send(HttpRequest.newBuilder(requestUri.resolve("/api/v1/auth/csrf")).GET(), cookies);
            HttpResponse<String> response = send(
                HttpRequest.newBuilder(requestUri.resolve("/api/v1/auth/login"))
                    .header(HttpHeaders.CONTENT_TYPE, "application/json")
                    .header(HttpHeaders.COOKIE, cookieHeader(cookies))
                    .header(CSRF_HEADER, cookies.get(CSRF_COOKIE))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(
                        Map.of("username", loginId, "password", PASSWORD)
                    ))),
                cookies
            );
            // 없는 사용자는 로그인하지 못한 상태 그대로 요청을 보낸다.
            int expected = updated == 1 ? 200 : 401;
            if (response.statusCode() != expected) {
                throw new IllegalStateException(
                    "Unexpected test login response: " + response.statusCode()
                );
            }
            return Map.copyOf(cookies);
        } catch (IOException exception) {
            throw new IllegalStateException("Test login failed", exception);
        }
    }

    private HttpResponse<String> send(HttpRequest.Builder request, Map<String, String> cookies)
        throws IOException {
        try {
            HttpResponse<String> response = httpClient.send(
                request.build(),
                HttpResponse.BodyHandlers.ofString()
            );
            List<String> setCookies = response.headers().allValues(HttpHeaders.SET_COOKIE);
            for (String setCookie : setCookies) {
                String pair = setCookie.split(";", 2)[0];
                String name = pair.substring(0, pair.indexOf('='));
                String value = pair.substring(name.length() + 1);
                if (value.isEmpty()) {
                    cookies.remove(name);
                } else {
                    cookies.put(name, value);
                }
            }
            return response;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Test login was interrupted", exception);
        }
    }

    private static String cookieHeader(Map<String, String> cookies) {
        StringBuilder header = new StringBuilder(CSRF_COOKIE + "=" + cookies.get(CSRF_COOKIE));
        if (cookies.containsKey(SESSION_COOKIE)) {
            header.append("; ").append(SESSION_COOKIE).append('=')
                .append(cookies.get(SESSION_COOKIE));
        }
        return header.toString();
    }
}
