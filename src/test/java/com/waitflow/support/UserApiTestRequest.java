package com.waitflow.support;

import com.waitflow.common.security.DemoUserContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;

public final class UserApiTestRequest {

    private UserApiTestRequest() {
    }

    public static HttpEntity<Void> userEntity(long userId) {
        return new HttpEntity<>(headers(userId));
    }

    public static <T> HttpEntity<T> userEntity(long userId, T body) {
        return new HttpEntity<>(body, headers(userId));
    }

    private static HttpHeaders headers(long userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(DemoUserContext.HEADER_NAME, Long.toString(userId));
        return headers;
    }
}
