package com.waitflow.common.security;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param maxFailuresPerAccount 한 IP에서 한 아이디로 window 동안 틀릴 수 있는 횟수
 * @param maxFailuresPerAddress 한 IP에서 아이디와 관계없이 window 동안 틀릴 수 있는 횟수
 * @param maxWait 먼저 온 요청의 비밀번호 확인이 끝나기를 기다리는 최대 시간
 */
@ConfigurationProperties("waitflow.login-limit")
public record LoginLimitProperties(
    @DefaultValue("5") int maxFailuresPerAccount,
    @DefaultValue("30") int maxFailuresPerAddress,
    @DefaultValue("10m") Duration window,
    @DefaultValue("3s") Duration maxWait
) {

    public LoginLimitProperties {
        if (maxFailuresPerAccount <= 0 || maxFailuresPerAddress <= 0) {
            throw new IllegalArgumentException("Login limits must be positive");
        }
        if (window.toMillis() <= 0 || maxWait.isNegative()) {
            throw new IllegalArgumentException("Login limit durations must be positive");
        }
    }
}
