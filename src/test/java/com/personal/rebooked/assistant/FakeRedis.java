package com.personal.rebooked.assistant;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** In-memory AssistantRedis for tests (no expiry). */
public class FakeRedis extends AssistantRedis {
    public final Map<String, String> values = new HashMap<>();

    public FakeRedis() {
        super(null);
    }

    @Override
    public long add(String key, long amount, Duration window) {
        long v = Long.parseLong(values.getOrDefault(key, "0")) + amount;
        values.put(key, Long.toString(v));
        return v;
    }

    @Override
    public long read(String key) {
        return Long.parseLong(values.getOrDefault(key, "0"));
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        values.put(key, value);
    }

    @Override
    public boolean exists(String key) {
        return values.containsKey(key);
    }

    @Override
    public boolean claim(String key, Duration ttl) {
        return values.putIfAbsent(key, "1") == null;
    }

    @Override
    public void delete(String key) {
        values.remove(key);
    }
}
