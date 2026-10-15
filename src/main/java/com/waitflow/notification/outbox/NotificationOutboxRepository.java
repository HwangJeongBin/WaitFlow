package com.waitflow.notification.outbox;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationOutboxRepository
    extends JpaRepository<NotificationOutboxEvent, Long> {

    @Query(value = """
        SELECT *
        FROM notification_outbox
        WHERE status = 'PENDING'
          AND next_attempt_at <= CURRENT_TIMESTAMP
        ORDER BY created_at, id
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<NotificationOutboxEvent> findDueForUpdate(@Param("batchSize") int batchSize);

    long countByStatus(NotificationOutboxStatus status);

    @Query("""
        SELECT MIN(event.createdAt)
        FROM NotificationOutboxEvent event
        WHERE event.status = :status
        """)
    Optional<OffsetDateTime> findOldestCreatedAtByStatus(
        @Param("status") NotificationOutboxStatus status
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        DELETE FROM notification_outbox
        WHERE id IN (
            SELECT id
            FROM notification_outbox
            WHERE status = 'PUBLISHED'
              AND published_at < :publishedBefore
            ORDER BY published_at, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        )
        """, nativeQuery = true)
    int deletePublishedBefore(
        @Param("publishedBefore") OffsetDateTime publishedBefore,
        @Param("batchSize") int batchSize
    );
}
