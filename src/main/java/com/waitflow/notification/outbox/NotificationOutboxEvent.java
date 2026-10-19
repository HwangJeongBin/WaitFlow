package com.waitflow.notification.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Entity
@Table(name = "notification_outbox")
public class NotificationOutboxEvent {

    public static final String VACANCY_EVENT = "VACANCY_NOTIFICATION_REQUESTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "event_type", nullable = false, length = 50)
    private String eventType;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private NotificationOutboxStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private OffsetDateTime nextAttemptAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private OffsetDateTime occurredAt;

    @Column(name = "published_at")
    private OffsetDateTime publishedAt;

    @Column(name = "last_error", length = 500)
    private String lastError;

    protected NotificationOutboxEvent() {
    }

    private NotificationOutboxEvent(
        UUID eventId,
        long slotId,
        OffsetDateTime occurredAt
    ) {
        this.eventId = eventId;
        this.eventType = VACANCY_EVENT;
        this.slotId = slotId;
        this.occurredAt = occurredAt;
        this.status = NotificationOutboxStatus.PENDING;
    }

    public static NotificationOutboxEvent vacancy(
        UUID eventId,
        long slotId,
        OffsetDateTime occurredAt
    ) {
        return new NotificationOutboxEvent(eventId, slotId, occurredAt);
    }

    @PrePersist
    void initializeTimestamps() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (createdAt == null) {
            createdAt = now;
        }
        if (nextAttemptAt == null) {
            nextAttemptAt = now;
        }
    }

    public void markPublished() {
        if (status != NotificationOutboxStatus.PENDING) {
            throw new IllegalStateException("Only a pending outbox event can be published");
        }
        status = NotificationOutboxStatus.PUBLISHED;
        publishedAt = OffsetDateTime.now(ZoneOffset.UTC);
        lastError = null;
    }

    public void markFailed(RuntimeException exception, Duration retryDelay) {
        if (status != NotificationOutboxStatus.PENDING) {
            throw new IllegalStateException("Only a pending outbox event can fail");
        }
        attempts++;
        nextAttemptAt = OffsetDateTime.now(ZoneOffset.UTC).plus(retryDelay);
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            message = exception.getClass().getSimpleName();
        }
        lastError = message.substring(0, Math.min(message.length(), 500));
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public Long getSlotId() {
        return slotId;
    }

    public OffsetDateTime getOccurredAt() {
        return occurredAt;
    }

    public NotificationOutboxStatus getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public OffsetDateTime getNextAttemptAt() {
        return nextAttemptAt;
    }

    public OffsetDateTime getPublishedAt() {
        return publishedAt;
    }

    public String getLastError() {
        return lastError;
    }
}
