package com.waitflow.notification.service;

@FunctionalInterface
public interface VacancyNotificationDispatcher {

    void dispatch(long slotId);
}
