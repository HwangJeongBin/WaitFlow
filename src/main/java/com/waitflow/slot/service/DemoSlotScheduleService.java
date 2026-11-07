package com.waitflow.slot.service;

import com.waitflow.slot.repository.DemoSlotScheduleRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DemoSlotScheduleService {

    private final DemoSlotScheduleRepository demoSlotScheduleRepository;
    private final int daysAhead;

    public DemoSlotScheduleService(
        DemoSlotScheduleRepository demoSlotScheduleRepository,
        @Value("${waitflow.demo.schedule.days-ahead:14}") int daysAhead
    ) {
        if (daysAhead <= 0) {
            throw new IllegalArgumentException("Demo schedule days-ahead must be positive");
        }
        this.demoSlotScheduleRepository = demoSlotScheduleRepository;
        this.daysAhead = daysAhead;
    }

    @Transactional
    public int replenish() {
        return demoSlotScheduleRepository.insertUpcomingSchedule(daysAhead);
    }
}
