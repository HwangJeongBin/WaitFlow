package com.waitflow.common.security;

public record UserSessionResponse(long userId, String name, String username, String role) {

    static UserSessionResponse from(DemoUserPrincipal principal) {
        return new UserSessionResponse(
            principal.userId(),
            principal.displayName(),
            principal.username(),
            "USER"
        );
    }
}
