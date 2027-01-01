package com.waitflow.common.security;

import com.waitflow.common.metrics.WaitflowMetrics;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

/** 한도에 닿은 요청은 비밀번호를 확인하기 전에 거절한다. */
class RateLimitedAuthenticationManager implements AuthenticationManager {

    private final AuthenticationManager delegate;
    private final LoginAttemptLimiter limiter;
    private final LoginScope scope;
    private final WaitflowMetrics metrics;

    RateLimitedAuthenticationManager(
        AuthenticationManager delegate,
        LoginAttemptLimiter limiter,
        LoginScope scope,
        WaitflowMetrics metrics
    ) {
        this.delegate = delegate;
        this.limiter = limiter;
        this.scope = scope;
        this.metrics = metrics;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        try (LoginAttemptLimiter.Attempt attempt = begin(authentication)) {
            Authentication result = check(authentication, attempt);
            attempt.succeeded();
            record("success");
            return result;
        } catch (TooManyLoginAttemptsException exception) {
            record("blocked");
            throw exception;
        }
    }

    private Authentication check(
        Authentication authentication,
        LoginAttemptLimiter.Attempt attempt
    ) {
        try {
            return delegate.authenticate(authentication);
        } catch (AuthenticationServiceException exception) {
            // DB 오류처럼 비밀번호를 확인하지 못한 경우는 사용자의 실패로 세지 않는다.
            throw exception;
        } catch (AuthenticationException exception) {
            attempt.failed();
            record("failure");
            throw exception;
        }
    }

    private LoginAttemptLimiter.Attempt begin(Authentication authentication) {
        String address = ((WebAuthenticationDetails) authentication.getDetails())
            .getRemoteAddress();
        return limiter.begin(scope, address, authentication.getName());
    }

    private void record(String outcome) {
        metrics.recordLoginAttempt(scope.name().toLowerCase(), outcome);
    }
}
