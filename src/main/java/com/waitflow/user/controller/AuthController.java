package com.waitflow.user.controller;

import com.waitflow.common.security.UserSessionResponse;
import com.waitflow.common.security.UserSessionService;
import com.waitflow.user.dto.LoginRequest;
import com.waitflow.user.dto.SignupRequest;
import com.waitflow.user.service.SignupService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final SignupService signupService;
    private final UserSessionService sessionService;

    public AuthController(SignupService signupService, UserSessionService sessionService) {
        this.signupService = signupService;
        this.sessionService = sessionService;
    }

    /** Token을 읽는 시점에 CSRF Cookie가 응답에 기록된다. */
    @GetMapping("/csrf")
    public ResponseEntity<Void> csrf(CsrfToken csrfToken) {
        csrfToken.getToken();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/signup")
    public ResponseEntity<Void> signup(@Valid @RequestBody SignupRequest request) {
        signupService.signup(request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/login")
    public UserSessionResponse login(
        @Valid @RequestBody LoginRequest login,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        return sessionService.login(login.username(), login.password(), request, response);
    }
}
