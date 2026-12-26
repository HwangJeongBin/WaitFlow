package com.waitflow.notification.service;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@FunctionalInterface
public interface VacancyNotificationDispatcher {

    void dispatch(VacancyNotificationMessage message);

    /**
     * 여러 메시지를 보내고 입력과 같은 순서로 결과를 반환한다. {@code sendWindow}가 지나면
     * 새 메시지를 보내지 않고 {@code NOT_SENT}로 남긴다.
     */
    default List<VacancyNotificationDispatchResult> dispatchAll(
        List<VacancyNotificationMessage> messages,
        Duration sendWindow
    ) {
        long startedAt = System.nanoTime();
        List<VacancyNotificationDispatchResult> results = new ArrayList<>(messages.size());
        for (VacancyNotificationMessage message : messages) {
            if (System.nanoTime() - startedAt > sendWindow.toNanos()) {
                results.add(VacancyNotificationDispatchResult.notSent());
                continue;
            }
            try {
                dispatch(message);
                results.add(VacancyNotificationDispatchResult.confirmed());
            } catch (RuntimeException exception) {
                results.add(VacancyNotificationDispatchResult.failed(exception));
            }
        }
        return results;
    }
}
