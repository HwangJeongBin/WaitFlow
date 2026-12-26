package com.waitflow.notification.outbox;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_outbox
        SET status = 'PUBLISHING',
            claim_token = :claimToken,
            lease_until = CURRENT_TIMESTAMP + (:leaseMillis * INTERVAL '1 millisecond')
        WHERE id IN (:ids)
          AND status = 'PENDING'
        """, nativeQuery = true)
    int claim(
        @Param("ids") Collection<Long> ids,
        @Param("claimToken") UUID claimToken,
        @Param("leaseMillis") long leaseMillis
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_outbox
        SET status = 'PENDING',
            attempts = attempts + 1,
            next_attempt_at = CURRENT_TIMESTAMP,
            claim_token = NULL,
            lease_until = NULL,
            last_error = 'Publish lease expired'
        WHERE id IN (
            SELECT id
            FROM notification_outbox
            WHERE status = 'PUBLISHING'
              AND lease_until <= CURRENT_TIMESTAMP
            ORDER BY lease_until, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        )
        """, nativeQuery = true)
    int recoverExpiredLeases(@Param("batchSize") int batchSize);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_outbox
        SET status = 'PUBLISHED',
            published_at = CURRENT_TIMESTAMP,
            claim_token = NULL,
            lease_until = NULL,
            last_error = NULL
        WHERE id IN (:ids)
          AND status = 'PUBLISHING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int markPublished(
        @Param("ids") Collection<Long> ids,
        @Param("claimToken") UUID claimToken
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_outbox
        SET status = 'PENDING',
            attempts = attempts + 1,
            next_attempt_at = :nextAttemptAt,
            claim_token = NULL,
            lease_until = NULL,
            last_error = :error
        WHERE id = :id
          AND status = 'PUBLISHING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int scheduleRetry(
        @Param("id") long id,
        @Param("claimToken") UUID claimToken,
        @Param("nextAttemptAt") OffsetDateTime nextAttemptAt,
        @Param("error") String error
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_outbox
        SET status = 'PENDING',
            claim_token = NULL,
            lease_until = NULL
        WHERE id IN (:ids)
          AND status = 'PUBLISHING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int release(
        @Param("ids") Collection<Long> ids,
        @Param("claimToken") UUID claimToken
    );

    long countByStatusIn(Collection<NotificationOutboxStatus> statuses);

    @Query("""
        SELECT MIN(event.createdAt)
        FROM NotificationOutboxEvent event
        WHERE event.status IN :statuses
        """)
    Optional<OffsetDateTime> findOldestCreatedAtByStatusIn(
        @Param("statuses") Collection<NotificationOutboxStatus> statuses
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
