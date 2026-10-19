package com.waitflow.notification.inbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "notification_inbox")
public class NotificationInbox {

    @Id
    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Column(name = "processed_at", nullable = false)
    private OffsetDateTime processedAt;

    protected NotificationInbox() {
    }

    public UUID getEventId() {
        return eventId;
    }

    public Long getSlotId() {
        return slotId;
    }

    public OffsetDateTime getProcessedAt() {
        return processedAt;
    }
}
