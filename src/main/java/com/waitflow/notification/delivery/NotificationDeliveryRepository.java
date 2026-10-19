package com.waitflow.notification.delivery;

import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationDeliveryRepository
    extends JpaRepository<NotificationDelivery, Long> {

    long countByStatus(NotificationDeliveryStatus status);
}
