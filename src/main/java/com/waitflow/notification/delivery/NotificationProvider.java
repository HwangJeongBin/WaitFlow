package com.waitflow.notification.delivery;

public interface NotificationProvider {

    void send(ClaimedNotificationDelivery delivery);
}
