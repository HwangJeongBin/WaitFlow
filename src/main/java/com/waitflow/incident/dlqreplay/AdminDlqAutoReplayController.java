package com.waitflow.incident.dlqreplay;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnDlqAutoReplay
@RequestMapping("/api/v1/admin/dlq-auto-replay")
public class AdminDlqAutoReplayController {

    private final DlqAutoReplayService service;

    public AdminDlqAutoReplayController(DlqAutoReplayService service) {
        this.service = service;
    }

    @GetMapping
    public DlqAutoReplayStatus status() {
        return service.status();
    }

    @PostMapping("/stop")
    public DlqAutoReplayStatus stop(Authentication authentication) {
        service.stop("운영자가 껐습니다.", authentication.getName());
        return service.status();
    }

    @PostMapping("/resume")
    public DlqAutoReplayStatus resume(Authentication authentication) {
        service.resume(authentication.getName());
        return service.status();
    }
}
