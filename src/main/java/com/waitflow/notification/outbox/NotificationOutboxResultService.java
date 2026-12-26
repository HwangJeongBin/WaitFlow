package com.waitflow.notification.outbox;

import com.waitflow.notification.service.VacancyNotificationDispatchResult;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationOutboxResultService {

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationOutboxRepository outboxRepository;
    private final Duration retryBaseDelay;
    private final Duration retryMaxDelay;

    public NotificationOutboxResultService(
        NotificationOutboxRepository outboxRepository,
        @Value("${waitflow.notification.outbox.retry-base-delay:1s}") Duration retryBaseDelay,
        @Value("${waitflow.notification.outbox.retry-max-delay:1m}") Duration retryMaxDelay
    ) {
        this.outboxRepository = outboxRepository;
        this.retryBaseDelay = retryBaseDelay;
        this.retryMaxDelay = retryMaxDelay;
    }

    @Transactional
    public RecordedResult record(
        NotificationOutboxClaim claim,
        List<VacancyNotificationDispatchResult> results
    ) {
        List<Long> confirmedIds = new ArrayList<>();
        List<Long> notSentIds = new ArrayList<>();
        int failed = 0;
        for (int index = 0; index < claim.items().size(); index++) {
            NotificationOutboxClaim.Item item = claim.items().get(index);
            VacancyNotificationDispatchResult result = results.get(index);
            switch (result.status()) {
                case CONFIRMED -> confirmedIds.add(item.id());
                case NOT_SENT -> notSentIds.add(item.id());
                case FAILED -> failed += outboxRepository.scheduleRetry(
                    item.id(),
                    claim.claimToken(),
                    OffsetDateTime.now(ZoneOffset.UTC).plus(retryDelay(item.attempts() + 1)),
                    truncate(result.error())
                );
            }
        }
        int published = confirmedIds.isEmpty()
            ? 0
            : outboxRepository.markPublished(confirmedIds, claim.claimToken());
        int released = notSentIds.isEmpty()
            ? 0
            : outboxRepository.release(notSentIds, claim.claimToken());
        int stale = claim.items().size() - published - failed - released;
        return new RecordedResult(published, failed, released, stale);
    }

    private Duration retryDelay(int attempt) {
        long multiplier = 1L << Math.min(attempt - 1, 20);
        Duration calculated;
        try {
            calculated = retryBaseDelay.multipliedBy(multiplier);
        } catch (ArithmeticException exception) {
            return retryMaxDelay;
        }
        return calculated.compareTo(retryMaxDelay) > 0 ? retryMaxDelay : calculated;
    }

    private String truncate(String error) {
        return error == null
            ? null
            : error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
    }

    /** {@code stale}은 임대를 잃어 기록하지 못한 건수다. */
    public record RecordedResult(int published, int failed, int released, int stale) {
    }
}
