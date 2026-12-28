package com.personal.rebooked.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Counters, cooldowns and locks for the assistant. Counters fail open (Redis down = no limit) so the assistant keeps
 * working; locks fail closed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantRedis {
    private final StringRedisTemplate redis;

    /** Adds amount to a fixed-window counter and returns the new value; 0 when Redis is down. */
    public long add(String key, long amount, Duration window) {
        try {
            Long value = redis.opsForValue().increment(key, amount);
            if (value != null && value == amount) redis.expire(key, window);
            return value == null ? 0 : value;
        } catch (Exception e) {
            log.warn("Assistant counter {} not updated: {}", key, e.toString());
            return 0;
        }
    }

    public long read(String key) {
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? 0 : Long.parseLong(value);
        } catch (Exception e) {
            return 0;
        }
    }

    public void set(String key, String value, Duration ttl) {
        try {
            redis.opsForValue().set(key, value, ttl);
        } catch (Exception e) {
            log.warn("Assistant key {} not set: {}", key, e.toString());
        }
    }

    public boolean exists(String key) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(key));
        } catch (Exception e) {
            return false;
        }
    }

    /** SET NX with a TTL; true when this caller got the lock. */
    public boolean claim(String key, Duration ttl) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, "1", ttl));
        } catch (Exception e) {
            return false;
        }
    }

    public void delete(String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.warn("Assistant key {} not deleted: {}", key, e.toString());
        }
    }
}
