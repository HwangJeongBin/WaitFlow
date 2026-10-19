package com.waitflow.notification.delivery;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationDeliveryRepository
    extends JpaRepository<NotificationDelivery, Long> {

    long countByStatus(NotificationDeliveryStatus status);

    List<NotificationDelivery> findByWaitlistIdOrderByCreatedAtDesc(long waitlistId);

    @Query("""
        SELECT MIN(delivery.createdAt)
        FROM NotificationDelivery delivery
        WHERE delivery.status = :status
        """)
    Optional<OffsetDateTime> findOldestCreatedAtByStatus(
        @Param("status") NotificationDeliveryStatus status
    );

    @Query(value = """
        SELECT count(*)
        FROM notification_deliveries
        WHERE status = 'PROCESSING'
          AND lease_until <= CURRENT_TIMESTAMP
        """, nativeQuery = true)
    long countExpiredProcessing();

    @Query(value = """
        SELECT *
        FROM notification_deliveries
        WHERE status = 'PENDING'
          AND next_attempt_at <= :now
        ORDER BY next_attempt_at, created_at, id
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<NotificationDelivery> findDueForUpdate(
        @Param("now") OffsetDateTime now,
        @Param("batchSize") int batchSize
    );

    @Query(value = """
        SELECT *
        FROM notification_deliveries
        WHERE status = 'PROCESSING'
          AND lease_until <= :now
        ORDER BY lease_until, id
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<NotificationDelivery> findExpiredForUpdate(
        @Param("now") OffsetDateTime now,
        @Param("batchSize") int batchSize
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_deliveries
        SET status = 'SENT',
            sent_at = CURRENT_TIMESTAMP,
            claim_token = NULL,
            lease_until = NULL,
            last_error = NULL
        WHERE id = :id
          AND status = 'PROCESSING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int markSent(
        @Param("id") long id,
        @Param("claimToken") UUID claimToken
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_deliveries
        SET status = 'PENDING',
            next_attempt_at = :nextAttemptAt,
            claim_token = NULL,
            lease_until = NULL,
            last_error = :lastError
        WHERE id = :id
          AND status = 'PROCESSING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int scheduleRetry(
        @Param("id") long id,
        @Param("claimToken") UUID claimToken,
        @Param("nextAttemptAt") OffsetDateTime nextAttemptAt,
        @Param("lastError") String lastError
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE notification_deliveries
        SET status = 'FAILED',
            failed_at = CURRENT_TIMESTAMP,
            claim_token = NULL,
            lease_until = NULL,
            last_error = :lastError
        WHERE id = :id
          AND status = 'PROCESSING'
          AND claim_token = :claimToken
        """, nativeQuery = true)
    int markFailed(
        @Param("id") long id,
        @Param("claimToken") UUID claimToken,
        @Param("lastError") String lastError
    );
}
