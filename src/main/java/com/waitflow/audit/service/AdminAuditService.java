package com.waitflow.audit.service;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.domain.AdminAuditLog;
import com.waitflow.audit.dto.AdminAuditLogResponse;
import com.waitflow.audit.repository.AdminAuditLogRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminAuditService {

    private final AdminAuditLogRepository auditLogRepository;

    public AdminAuditService(AdminAuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    public void record(
        String actorUsername,
        AdminAuditAction action,
        String targetType,
        long targetId,
        String description
    ) {
        auditLogRepository.save(AdminAuditLog.record(
            actorUsername,
            action,
            targetType,
            targetId,
            description
        ));
    }

    @Transactional(readOnly = true)
    public List<AdminAuditLogResponse> getRecentLogs() {
        return auditLogRepository.findFirst50ByOrderByCreatedAtDescIdDesc()
            .stream()
            .map(AdminAuditLogResponse::from)
            .toList();
    }
}
