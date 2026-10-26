package com.waitflow.user.dto;

import com.waitflow.user.domain.User;

public record UserResponse(long userId, String name) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getName());
    }
}
