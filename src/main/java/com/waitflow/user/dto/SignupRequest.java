package com.waitflow.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

public record SignupRequest(
    @NotNull @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{3,29}") String username,
    @NotNull @Size(min = 8) String password,
    @NotBlank @Size(max = 100) String name
) {

    private static final int BCRYPT_MAX_BYTES = 72;

    @AssertTrue(message = "password must not exceed 72 bytes")
    public boolean isPasswordWithinBcryptLimit() {
        return password == null
            || password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
    }

    @Override
    public String toString() {
        return "SignupRequest[username=" + username + "]";
    }
}
