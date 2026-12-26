package com.waitflow.notification.service;

public record VacancyNotificationDispatchResult(Status status, String error) {

    public enum Status {
        /** 전달이 확인됐다. */
        CONFIRMED,
        /** 실패했거나 확인을 받지 못했다. 실제로는 전달됐을 수도 있다. */
        FAILED,
        /** 보내지 않았다. 재시도 횟수를 늘리지 않고 바로 반납할 수 있다. */
        NOT_SENT
    }

    public static VacancyNotificationDispatchResult confirmed() {
        return new VacancyNotificationDispatchResult(Status.CONFIRMED, null);
    }

    public static VacancyNotificationDispatchResult failed(String error) {
        return new VacancyNotificationDispatchResult(Status.FAILED, error);
    }

    public static VacancyNotificationDispatchResult failed(Exception exception) {
        String message = exception.getMessage();
        return failed(
            message == null || message.isBlank()
                ? exception.getClass().getSimpleName()
                : message
        );
    }

    public static VacancyNotificationDispatchResult notSent() {
        return new VacancyNotificationDispatchResult(Status.NOT_SENT, null);
    }
}
