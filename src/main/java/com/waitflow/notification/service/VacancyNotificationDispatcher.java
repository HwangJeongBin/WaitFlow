package com.waitflow.notification.service;

import com.waitflow.notification.messaging.VacancyNotificationMessage;

@FunctionalInterface
public interface VacancyNotificationDispatcher {

    void dispatch(VacancyNotificationMessage message);
}
