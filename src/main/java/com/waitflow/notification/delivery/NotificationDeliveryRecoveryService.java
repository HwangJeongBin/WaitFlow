package com.waitflow.notification.delivery;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationDeliveryRecoveryService {

    private final NotificationDeliveryRepository deliveryRepository;
    private final int batchSize;
    private final int maxAttempts;

    public NotificationDeliveryRecoveryService(
        NotificationDeliveryRepository deliveryRepository,
        @Value("${waitflow.notification.delivery.batch-size:50}") int batchSize,
        @Value("${waitflow.notification.delivery.max-attempts:5}") int maxAttempts
    ) {
        this.deliveryRepository = deliveryRepository;
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
    }

    @Transactional
    public int recoverExpired() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<NotificationDelivery> expired = deliveryRepository.findExpiredForUpdate(
            now,
            batchSize
        );
        expired.forEach(delivery -> delivery.recoverExpired(now, maxAttempts));
        return expired.size();
    }
}
