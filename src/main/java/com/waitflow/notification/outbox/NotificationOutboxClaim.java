package com.waitflow.notification.outbox;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import java.util.List;
import java.util.UUID;

/** 한 번에 가져온 작업 묶음. {@code claimToken}을 가진 작업자만 결과를 기록할 수 있다. */
public record NotificationOutboxClaim(UUID claimToken, List<Item> items, int recovered) {

    public record Item(long id, int attempts, VacancyNotificationMessage message) {
    }
}
