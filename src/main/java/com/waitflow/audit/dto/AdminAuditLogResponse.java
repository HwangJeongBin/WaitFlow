package com.waitflow.audit.dto;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.domain.AdminAuditLog;
import java.time.OffsetDateTime;

public record AdminAuditLogResponse(
    long auditLogId,
    String actorUsername,
    AdminAuditAction action,
    String targetType,
    long targetId,
    String description,
    OffsetDateTime createdAt
) {
    public static AdminAuditLogResponse from(AdminAuditLog auditLog) {
        return new AdminAuditLogResponse(
            auditLog.getId(),
            auditLog.getActorUsername(),
            auditLog.getAction(),
            auditLog.getTargetType(),
            auditLog.getTargetId(),
            auditLog.getDescription(),
            auditLog.getCreatedAt()
        );
    }
}
