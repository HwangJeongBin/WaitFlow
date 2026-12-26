package com.waitflow.notification.outbox;

import com.waitflow.notification.outbox.NotificationOutboxResultService.RecordedResult;
import com.waitflow.notification.service.VacancyNotificationDispatchResult;
import com.waitflow.notification.service.VacancyNotificationDispatcher;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 작업 가져오기, 발행, 결과 기록을 차례로 실행한다. 발행과 확인 대기 중에 DB 연결을 잡지
 * 않도록 이 클래스에는 {@code @Transactional}을 붙이지 않는다.
 */
@Service
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class NotificationOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxPublisher.class);
    private static final String EVENTS_METRIC = "waitflow.notification.outbox.events";

    private final NotificationOutboxClaimService claimService;
    private final NotificationOutboxResultService resultService;
    private final VacancyNotificationDispatcher notificationDispatcher;
    private final MeterRegistry meterRegistry;
    private final Duration sendWindow;

    public NotificationOutboxPublisher(
        NotificationOutboxClaimService claimService,
        NotificationOutboxResultService resultService,
        VacancyNotificationDispatcher notificationDispatcher,
        MeterRegistry meterRegistry,
        @Value("${waitflow.notification.outbox.lease-duration:3m}") Duration leaseDuration,
        @Value("${waitflow.notification.outbox.confirm-timeout:5s}") Duration confirmTimeout
    ) {
        this.claimService = claimService;
        this.resultService = resultService;
        this.notificationDispatcher = notificationDispatcher;
        this.meterRegistry = meterRegistry;
        // 마지막 메시지를 보낸 뒤에도 확인 대기와 결과 기록을 임대 안에 끝낼 시간을 남긴다.
        this.sendWindow = leaseDuration.minus(confirmTimeout.multipliedBy(2));
        if (!sendWindow.isPositive()) {
            throw new IllegalArgumentException(
                "Outbox lease-duration must be longer than twice the confirm-timeout"
            );
        }
        for (String outcome : List.of("published", "failed", "released", "stale", "recovered")) {
            meterRegistry.counter(EVENTS_METRIC, "outcome", outcome);
        }
    }

    public int publishPending() {
        NotificationOutboxClaim claim = claimService.claimDue();
        if (claim.recovered() > 0) {
            count("recovered", claim.recovered());
            log.warn("Recovered expired outbox leases: count={}", claim.recovered());
        }
        if (claim.items().isEmpty()) {
            return 0;
        }

        List<VacancyNotificationDispatchResult> results = notificationDispatcher.dispatchAll(
            claim.items().stream().map(NotificationOutboxClaim.Item::message).toList(),
            sendWindow
        );
        RecordedResult recorded = resultService.record(claim, results);

        count("published", recorded.published());
        count("failed", recorded.failed());
        count("released", recorded.released());
        count("stale", recorded.stale());
        if (recorded.published() < claim.items().size()) {
            log.warn(
                "Outbox publish incomplete: claimed={}, published={}, failed={}, released={}, "
                    + "stale={}, firstError={}",
                claim.items().size(),
                recorded.published(),
                recorded.failed(),
                recorded.released(),
                recorded.stale(),
                results.stream()
                    .map(VacancyNotificationDispatchResult::error)
                    .filter(error -> error != null)
                    .findFirst()
                    .orElse("none")
            );
        }
        return claim.items().size();
    }

    private void count(String outcome, int amount) {
        meterRegistry.counter(EVENTS_METRIC, "outcome", outcome).increment(amount);
    }
}
