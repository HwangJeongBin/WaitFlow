package com.waitflow.slot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.demo.schedule.enabled", havingValue = "true")
public class DemoSlotScheduleJob implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSlotScheduleJob.class);

    private final DemoSlotScheduleService demoSlotScheduleService;

    public DemoSlotScheduleJob(DemoSlotScheduleService demoSlotScheduleService) {
        this.demoSlotScheduleService = demoSlotScheduleService;
    }

    @Override
    public void run(ApplicationArguments args) {
        replenish("startup");
    }

    @Scheduled(
        cron = "${waitflow.demo.schedule.cron:0 5 0 * * *}",
        zone = "${waitflow.demo.schedule.zone:Asia/Seoul}"
    )
    public void replenishDaily() {
        replenish("daily");
    }

    private void replenish(String trigger) {
        int inserted = demoSlotScheduleService.replenish();
        log.info("Demo slot schedule replenished: trigger={}, inserted={}", trigger, inserted);
    }
}
