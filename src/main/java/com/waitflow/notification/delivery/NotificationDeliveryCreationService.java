package com.waitflow.notification.delivery;

import com.waitflow.waitlist.domain.Waitlist;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class NotificationDeliveryCreationService {

    private final NotificationDeliveryRepository deliveryRepository;
    private final boolean enabled;

    public NotificationDeliveryCreationService(
        NotificationDeliveryRepository deliveryRepository,
        @Value("${waitflow.notification.delivery.enabled:false}") boolean enabled
    ) {
        this.deliveryRepository = deliveryRepository;
        this.enabled = enabled;
    }

    public void createPending(
        UUID eventId,
        long slotId,
        OffsetDateTime occurredAt,
        List<Waitlist> waitlists
    ) {
        if (!enabled || waitlists.isEmpty()) {
            return;
        }
        List<NotificationDelivery> deliveries = waitlists.stream()
            .map(waitlist -> NotificationDelivery.pending(
                eventId,
                waitlist.getId(),
                waitlist.getUserId(),
                slotId,
                occurredAt
            ))
            .toList();
        deliveryRepository.saveAllAndFlush(deliveries);
    }
}
