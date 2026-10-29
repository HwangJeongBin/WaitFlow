package com.waitflow.common.security;

import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminAuthenticationController {

    @GetMapping("/session")
    public AdminSessionResponse session(Principal principal) {
        return new AdminSessionResponse(principal.getName(), "ADMIN");
    }
}
