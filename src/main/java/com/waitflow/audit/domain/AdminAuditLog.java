package com.waitflow.audit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "admin_audit_logs")
public class AdminAuditLog {

    private static final int MAX_DESCRIPTION_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_username", nullable = false, length = 100)
    private String actorUsername;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private AdminAuditAction action;

    @Column(name = "target_type", nullable = false, length = 30)
    private String targetType;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(nullable = false, length = MAX_DESCRIPTION_LENGTH)
    private String description;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected AdminAuditLog() {
    }

    private AdminAuditLog(
        String actorUsername,
        AdminAuditAction action,
        String targetType,
        long targetId,
        String description
    ) {
        if (actorUsername == null || actorUsername.isBlank()) {
            throw new IllegalArgumentException("Actor username is required");
        }
        if (action == null) {
            throw new IllegalArgumentException("Audit action is required");
        }
        if (targetType == null || targetType.isBlank()) {
            throw new IllegalArgumentException("Audit target type is required");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Audit description is required");
        }
        this.actorUsername = actorUsername.trim();
        this.action = action;
        this.targetType = targetType.trim();
        this.targetId = targetId;
        this.description = description.substring(
            0,
            Math.min(description.length(), MAX_DESCRIPTION_LENGTH)
        );
    }

    public static AdminAuditLog record(
        String actorUsername,
        AdminAuditAction action,
        String targetType,
        long targetId,
        String description
    ) {
        return new AdminAuditLog(
            actorUsername,
            action,
            targetType,
            targetId,
            description
        );
    }

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public Long getId() {
        return id;
    }

    public String getActorUsername() {
        return actorUsername;
    }

    public AdminAuditAction getAction() {
        return action;
    }

    public String getTargetType() {
        return targetType;
    }

    public Long getTargetId() {
        return targetId;
    }

    public String getDescription() {
        return description;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
