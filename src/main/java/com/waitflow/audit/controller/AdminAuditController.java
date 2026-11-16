package com.waitflow.audit.controller;

import com.waitflow.audit.dto.AdminAuditLogResponse;
import com.waitflow.audit.service.AdminAuditService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/audit-logs")
public class AdminAuditController {

    private final AdminAuditService adminAuditService;

    public AdminAuditController(AdminAuditService adminAuditService) {
        this.adminAuditService = adminAuditService;
    }

    @GetMapping
    public ResponseEntity<List<AdminAuditLogResponse>> getRecentLogs() {
        return ResponseEntity.ok(adminAuditService.getRecentLogs());
    }
}
