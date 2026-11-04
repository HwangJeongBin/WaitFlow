package com.waitflow.reservation.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.ReservationHold;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class ReservationHoldStore {

    private static final Logger log = LoggerFactory.getLogger(ReservationHoldStore.class);
    private static final String KEY_PREFIX = "{waitflow:hold}:";
    private static final DefaultRedisScript<Long> ACQUIRE_SCRIPT = new DefaultRedisScript<>("""
        redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', ARGV[3])
        if redis.call('EXISTS', KEYS[2]) == 1 then
            return -1
        end
        if redis.call('ZCARD', KEYS[3]) >= tonumber(ARGV[6]) then
            return 0
        end
        redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[5])
        redis.call('SET', KEYS[2], ARGV[1], 'PX', ARGV[5])
        redis.call('ZADD', KEYS[3], ARGV[4], ARGV[1])
        redis.call('PEXPIRE', KEYS[3], tonumber(ARGV[5]) * 2)
        return 1
        """, Long.class);
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
        redis.call('DEL', KEYS[1])
        if redis.call('GET', KEYS[2]) == ARGV[1] then
            redis.call('DEL', KEYS[2])
        end
        return redis.call('ZREM', KEYS[3], ARGV[1])
        """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public ReservationHoldStore(
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        @Value("${waitflow.reservation.hold-ttl:30s}") Duration ttl
    ) {
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Reservation hold TTL must be positive");
        }
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttl = ttl;
    }

    public ReservationHold acquire(long slotId, long userId, int capacityLimit) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ReservationHold hold = new ReservationHold(
            UUID.randomUUID().toString(),
            slotId,
            userId,
            now.plus(ttl)
        );

        try {
            String payload = objectMapper.writeValueAsString(hold);
            Long result = redisTemplate.execute(
                ACQUIRE_SCRIPT,
                List.of(dataKey(hold.holdId()), userKey(userId), slotKey(slotId)),
                hold.holdId(),
                payload,
                Long.toString(now.toInstant().toEpochMilli()),
                Long.toString(hold.expiresAt().toInstant().toEpochMilli()),
                Long.toString(ttl.toMillis()),
                Integer.toString(capacityLimit)
            );
            if (result == null) {
                throw unavailable();
            }
            if (result == -1L) {
                throw new BusinessException(ErrorCode.ALREADY_HELD);
            }
            if (result == 0L) {
                throw new BusinessException(ErrorCode.HOLD_UNAVAILABLE);
            }
            return hold;
        } catch (JsonProcessingException | DataAccessException exception) {
            log.warn("Reservation hold acquisition failed: slotId={}, userId={}", slotId, userId);
            throw unavailable();
        }
    }

    public Optional<ReservationHold> get(String holdId) {
        try {
            String payload = redisTemplate.opsForValue().get(dataKey(holdId));
            if (payload == null) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(payload, ReservationHold.class));
        } catch (JsonProcessingException | DataAccessException exception) {
            log.warn("Reservation hold lookup failed: holdId={}", holdId);
            throw unavailable();
        }
    }

    public Optional<ReservationHold> findByUserId(long userId) {
        try {
            String holdId = redisTemplate.opsForValue().get(userKey(userId));
            if (holdId == null) {
                return Optional.empty();
            }
            return get(holdId).filter(hold -> hold.userId() == userId);
        } catch (DataAccessException exception) {
            log.warn("Reservation hold lookup failed: userId={}", userId);
            throw unavailable();
        }
    }

    public void release(ReservationHold hold) {
        try {
            redisTemplate.execute(
                RELEASE_SCRIPT,
                List.of(
                    dataKey(hold.holdId()),
                    userKey(hold.userId()),
                    slotKey(hold.slotId())
                ),
                hold.holdId()
            );
        } catch (DataAccessException exception) {
            log.warn("Reservation hold release failed: holdId={}", hold.holdId());
            throw unavailable();
        }
    }

    private BusinessException unavailable() {
        return new BusinessException(ErrorCode.HOLD_SERVICE_UNAVAILABLE);
    }

    private String dataKey(String holdId) {
        return KEY_PREFIX + "data:" + holdId;
    }

    private String userKey(long userId) {
        return KEY_PREFIX + "user:" + userId;
    }

    private String slotKey(long slotId) {
        return KEY_PREFIX + "slot:" + slotId;
    }
}
