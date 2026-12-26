package com.waitflow.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/user")
public class UserAuthenticationController {

    @GetMapping("/session")
    public UserSessionResponse session(Authentication authentication) {
        return UserSessionResponse.from((DemoUserPrincipal) authentication.getPrincipal());
    }
}
