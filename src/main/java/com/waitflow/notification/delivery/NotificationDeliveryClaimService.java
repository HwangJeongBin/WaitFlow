package com.waitflow.notification.delivery;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationDeliveryClaimService {

    private final NotificationDeliveryRepository deliveryRepository;
    private final int batchSize;
    private final Duration leaseDuration;

    public NotificationDeliveryClaimService(
        NotificationDeliveryRepository deliveryRepository,
        @Value("${waitflow.notification.delivery.batch-size:50}") int batchSize,
        @Value("${waitflow.notification.delivery.lease-duration:30s}")
        Duration leaseDuration
    ) {
        this.deliveryRepository = deliveryRepository;
        this.batchSize = batchSize;
        this.leaseDuration = leaseDuration;
    }

    @Transactional
    public List<ClaimedNotificationDelivery> claimDue() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<NotificationDelivery> due = deliveryRepository.findDueForUpdate(
            now,
            batchSize
        );
        List<ClaimedNotificationDelivery> claimed = new ArrayList<>(due.size());
        for (NotificationDelivery delivery : due) {
            delivery.claim(UUID.randomUUID(), now.plus(leaseDuration));
            claimed.add(ClaimedNotificationDelivery.from(delivery));
        }
        return claimed;
    }
}
