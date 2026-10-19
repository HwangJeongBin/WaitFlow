package com.waitflow.notification.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class NotificationSlotLock {

    private static final String LOCK_KEY_PREFIX = "waitflow:vacancy-notification:";

    private final JdbcTemplate jdbcTemplate;

    public NotificationSlotLock(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void lock(long slotId) {
        jdbcTemplate.queryForObject(
            "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))",
            Integer.class,
            LOCK_KEY_PREFIX + slotId
        );
    }
}
