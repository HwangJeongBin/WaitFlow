package com.waitflow.common.security;

import org.springframework.security.core.AuthenticationException;

/** 비밀번호를 확인하지 않고 거절했다는 뜻이다. 비밀번호가 맞았는지는 알 수 없다. */
public class TooManyLoginAttemptsException extends AuthenticationException {

    private final long retryAfterSeconds;

    TooManyLoginAttemptsException(long retryAfterSeconds) {
        super("Too many login attempts");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
