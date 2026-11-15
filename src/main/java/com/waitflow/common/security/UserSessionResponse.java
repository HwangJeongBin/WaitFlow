package com.waitflow.common.security;

public record UserSessionResponse(long userId, String name, String username, String role) {
}
