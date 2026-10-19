package com.waitflow.notification.inbox;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationInboxRepository extends JpaRepository<NotificationInbox, UUID> {

    @Modifying(flushAutomatically = true)
    @Query(value = """
        INSERT INTO notification_inbox (event_id, slot_id, processed_at)
        VALUES (:eventId, :slotId, CURRENT_TIMESTAMP)
        ON CONFLICT (event_id) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
        @Param("eventId") UUID eventId,
        @Param("slotId") long slotId
    );
}
