package com.waitflow.notification.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Entity
@Table(
    name = "notification_deliveries",
    uniqueConstraints = @UniqueConstraint(
        name = "uq_notification_delivery_recipient",
        columnNames = {"event_id", "waitlist_id", "channel"}
    )
)
public class NotificationDelivery {

    private static final int MAX_ERROR_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "waitlist_id", nullable = false)
    private Long waitlistId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private NotificationChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private NotificationDeliveryStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private OffsetDateTime nextAttemptAt;

    @Column(name = "claim_token")
    private UUID claimToken;

    @Column(name = "lease_until")
    private OffsetDateTime leaseUntil;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private OffsetDateTime occurredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    @Column(name = "failed_at")
    private OffsetDateTime failedAt;

    @Column(name = "last_error", length = MAX_ERROR_LENGTH)
    private String lastError;

    protected NotificationDelivery() {
    }

    private NotificationDelivery(
        UUID eventId,
        long waitlistId,
        long userId,
        long slotId,
        OffsetDateTime occurredAt
    ) {
        if (eventId == null) {
            throw new IllegalArgumentException("Event id is required");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("Event occurrence time is required");
        }
        this.eventId = eventId;
        this.waitlistId = waitlistId;
        this.userId = userId;
        this.slotId = slotId;
        this.channel = NotificationChannel.WEBHOOK;
        this.status = NotificationDeliveryStatus.PENDING;
        this.occurredAt = occurredAt;
    }

    public static NotificationDelivery pending(
        UUID eventId,
        long waitlistId,
        long userId,
        long slotId,
        OffsetDateTime occurredAt
    ) {
        return new NotificationDelivery(
            eventId,
            waitlistId,
            userId,
            slotId,
            occurredAt
        );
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

    public void claim(UUID token, OffsetDateTime claimedUntil) {
        requireStatus(NotificationDeliveryStatus.PENDING);
        if (token == null || claimedUntil == null) {
            throw new IllegalArgumentException("Claim token and lease expiry are required");
        }
        status = NotificationDeliveryStatus.PROCESSING;
        attempts++;
        claimToken = token;
        leaseUntil = claimedUntil;
    }

    public void markSent(UUID token) {
        requireClaim(token);
        status = NotificationDeliveryStatus.SENT;
        sentAt = OffsetDateTime.now(ZoneOffset.UTC);
        lastError = null;
        clearClaim();
    }

    public void scheduleRetry(UUID token, OffsetDateTime retryAt, String error) {
        requireClaim(token);
        if (retryAt == null) {
            throw new IllegalArgumentException("Retry time is required");
        }
        status = NotificationDeliveryStatus.PENDING;
        nextAttemptAt = retryAt;
        lastError = truncate(error);
        clearClaim();
    }

    public void markFailed(UUID token, String error) {
        requireClaim(token);
        status = NotificationDeliveryStatus.FAILED;
        failedAt = OffsetDateTime.now(ZoneOffset.UTC);
        lastError = truncate(error);
        clearClaim();
    }

    public NotificationDeliveryStatus recoverExpired(
        OffsetDateTime now,
        int maxAttempts
    ) {
        requireStatus(NotificationDeliveryStatus.PROCESSING);
        if (now == null || leaseUntil == null || leaseUntil.isAfter(now)) {
            throw new IllegalStateException("Notification delivery lease has not expired");
        }
        lastError = "Notification delivery lease expired";
        if (attempts >= maxAttempts) {
            status = NotificationDeliveryStatus.FAILED;
            failedAt = now;
        } else {
            status = NotificationDeliveryStatus.PENDING;
            nextAttemptAt = now;
        }
        clearClaim();
        return status;
    }

    private void requireStatus(NotificationDeliveryStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(
                "Expected delivery status " + expected + " but was " + status
            );
        }
    }

    private void requireClaim(UUID token) {
        requireStatus(NotificationDeliveryStatus.PROCESSING);
        if (token == null || !token.equals(claimToken)) {
            throw new IllegalStateException("Notification delivery claim token does not match");
        }
    }

    private void clearClaim() {
        claimToken = null;
        leaseUntil = null;
    }

    private String truncate(String error) {
        if (error == null || error.isBlank()) {
            return null;
        }
        return error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public Long getWaitlistId() {
        return waitlistId;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getSlotId() {
        return slotId;
    }

    public NotificationChannel getChannel() {
        return channel;
    }

    public NotificationDeliveryStatus getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public OffsetDateTime getNextAttemptAt() {
        return nextAttemptAt;
    }

    public UUID getClaimToken() {
        return claimToken;
    }

    public OffsetDateTime getLeaseUntil() {
        return leaseUntil;
    }

    public OffsetDateTime getOccurredAt() {
        return occurredAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getSentAt() {
        return sentAt;
    }

    public OffsetDateTime getFailedAt() {
        return failedAt;
    }

    public String getLastError() {
        return lastError;
    }
}
