package com.waitflow.slot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.slot.dto.SlotResponse;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class SlotCache {

    private static final Logger log = LoggerFactory.getLogger(SlotCache.class);
    private static final String KEY_PREFIX = "slot:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final Duration ttl;

    public SlotCache(
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        @Value("${waitflow.cache.slot.enabled:true}") boolean enabled,
        @Value("${waitflow.cache.slot.ttl:5m}") Duration ttl
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.ttl = ttl;
    }

    public Optional<SlotResponse> get(long slotId) {
        if (!enabled) {
            return Optional.empty();
        }

        try {
            String cached = redisTemplate.opsForValue().get(key(slotId));
            if (cached == null) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(cached, SlotResponse.class));
        } catch (JsonProcessingException | DataAccessException exception) {
            log.warn("Slot cache read failed; falling back to PostgreSQL: slotId={}", slotId);
            return Optional.empty();
        }
    }

    public void put(SlotResponse slot) {
        if (!enabled) {
            return;
        }

        try {
            String value = objectMapper.writeValueAsString(slot);
            redisTemplate.opsForValue().set(key(slot.slotId()), value, ttl);
        } catch (JsonProcessingException | DataAccessException exception) {
            log.warn("Slot cache write failed; PostgreSQL response is still valid: slotId={}",
                slot.slotId());
        }
    }

    public void evict(long slotId) {
        if (!enabled) {
            return;
        }

        try {
            redisTemplate.delete(key(slotId));
        } catch (DataAccessException exception) {
            log.warn("Slot cache eviction failed: slotId={}", slotId);
        }
    }

    private String key(long slotId) {
        return KEY_PREFIX + slotId;
    }
}
