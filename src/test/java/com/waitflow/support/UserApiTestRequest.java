package com.waitflow.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/**
 * 사용자 API 요청을 만든다. {@link UserSessionTestLogin}이 전송 직전에 표시용 Header를
 * 실제 로그인으로 받은 Session Cookie와 CSRF Token으로 바꾼다.
 */
public final class UserApiTestRequest {

    static final String TEST_USER_HEADER = "X-Test-User-Id";

    private UserApiTestRequest() {
    }

    public static HttpEntity<Void> userEntity(long userId) {
        return new HttpEntity<>(userHeaders(userId));
    }

    public static <T> HttpEntity<T> userEntity(long userId, T body) {
        return new HttpEntity<>(body, userHeaders(userId));
    }

    public static HttpHeaders userHeaders(long userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(TEST_USER_HEADER, Long.toString(userId));
        return headers;
    }

    /** 동시 요청 시험에서 로그인 시간이 요청 시점을 흩뜨리지 않도록 미리 로그인한다. */
    public static void signIn(TestRestTemplate restTemplate, long... userIds) {
        for (long userId : userIds) {
            assertThat(restTemplate.exchange(
                "/api/v1/user/session",
                HttpMethod.GET,
                userEntity(userId),
                String.class
            ).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }
}
