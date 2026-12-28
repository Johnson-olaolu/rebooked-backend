package com.personal.rebooked.assistant.provider;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.AssistantRedis;
import dev.langchain4j.exception.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.output.TokenUsage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The model providers in fallback order (§25a). A provider is skipped while it's cooling down after a failure, or
 * when its free-tier budget for the minute or the day is nearly spent. Budgets are shared by every user because free
 * tiers are per account.
 */
@Slf4j
@Component
public class ProviderRouter {
    static final ZoneId ZONE = ZoneId.of("Africa/Lagos");
    /** Stop at 95% of a token budget: a turn's size isn't known until it's done. */
    static final double TOKEN_HEADROOM = 0.95;
    static final Duration MAX_COOLDOWN = Duration.ofMinutes(10);
    /** "try again in 7.5s", "in 1m30.5s", "in 450ms", "in 2m"; a number without a unit doesn't count. */
    private static final Pattern TRY_AGAIN = Pattern.compile(
            "try again in\\s+(?:(\\d+)m(?!s))?\\s*(?:(\\d+(?:\\.\\d+)?)(ms|s))?", Pattern.CASE_INSENSITIVE);

    /** A configured provider with its models built. vision is null when it has no vision model. */
    public record Handle(String name, AssistantProperties.Provider config, ChatModel chat,
                         StreamingChatModel streaming, ChatModel vision) {
        public boolean streams() {
            return config.isStreaming() && streaming != null;
        }
    }

    /** Builds the models for one provider; replaced in tests. */
    public interface ModelFactory {
        ChatModel chat(AssistantProperties.Provider config, String model);

        StreamingChatModel streaming(AssistantProperties.Provider config, String model);
    }

    private final AssistantProperties properties;
    private final AssistantRedis redis;
    private final List<Handle> handles = new ArrayList<>();

    @org.springframework.beans.factory.annotation.Autowired
    public ProviderRouter(AssistantProperties properties, AssistantRedis redis) {
        this(properties, redis, new OpenAiCompatibleModels());
    }

    public ProviderRouter(AssistantProperties properties, AssistantRedis redis, ModelFactory factory) {
        this.properties = properties;
        this.redis = redis;
        for (String name : properties.getProviders()) {
            String key = name.trim();
            AssistantProperties.Provider config = properties.getProvider().get(key);
            if (config == null || isBlank(config.getBaseUrl()) || isBlank(config.getChatModel())
                    || (isBlank(config.getApiKey()) && !key.equals("ollama"))) {
                log.warn("Assistant provider '{}' is not configured (base-url, chat-model and api-key are needed); skipped", key);
                continue;
            }
            ChatModel vision = isBlank(config.getVisionModel()) ? null : factory.chat(config, config.getVisionModel());
            handles.add(new Handle(key, config, factory.chat(config, config.getChatModel()),
                    factory.streaming(config, config.getChatModel()), vision));
            log.info("Assistant provider '{}' ready: model {}{}", key, config.getChatModel(),
                    vision == null ? "" : ", vision " + config.getVisionModel());
        }
        if (handles.isEmpty()) log.warn("No assistant provider is configured: the assistant will answer 'offline'");
    }

    public boolean anyConfigured() {
        return !handles.isEmpty();
    }

    /** Providers to try for a chat round, in order. */
    public List<Handle> available() {
        return handles.stream().filter(h -> !coolingDown(h.name()) && withinBudget(h)).toList();
    }

    /** Providers with a vision model to try, in order. */
    public List<Handle> availableForVision() {
        return available().stream().filter(h -> h.vision() != null).toList();
    }

    public boolean visionConfigured() {
        return handles.stream().anyMatch(h -> h.vision() != null);
    }

    /** Count one request against the provider's budgets; call before sending it. */
    public void recordRequest(Handle handle) {
        redis.add(minuteKey(handle.name(), "req"), 1, Duration.ofMinutes(1));
        redis.add(dayKey(handle.name(), "req"), 1, Duration.ofDays(2));
    }

    public void recordUsage(Handle handle, TokenUsage usage) {
        if (usage == null || usage.totalTokenCount() == null) return;
        int tokens = usage.totalTokenCount();
        redis.add(minuteKey(handle.name(), "tok"), tokens, Duration.ofMinutes(1));
        redis.add(dayKey(handle.name(), "tok"), tokens, Duration.ofDays(2));
    }

    /** Put the provider aside after a failure; returns the cooldown applied (zero for a request-specific error). */
    public Duration recordFailure(Handle handle, Throwable error) {
        Duration cooldown = cooldownFor(error, properties.getProviderCooldown(), properties.getProviderConfigCooldown());
        if (!cooldown.isZero()) {
            redis.set(cooldownKey(handle.name()), "1", cooldown);
            log.warn("Assistant provider '{}' failed ({}); cooling down for {}s", handle.name(),
                    root(error).getClass().getSimpleName(), cooldown.toSeconds());
        } else {
            log.warn("Assistant provider '{}' rejected the request ({}); trying the next one", handle.name(),
                    root(error).getClass().getSimpleName());
        }
        return cooldown;
    }

    boolean coolingDown(String name) {
        return redis.exists(cooldownKey(name));
    }

    boolean withinBudget(Handle handle) {
        AssistantProperties.Provider c = handle.config();
        if (over(minuteKey(handle.name(), "req"), c.getRequestsPerMinute(), 1.0)) return false;
        if (over(dayKey(handle.name(), "req"), c.getRequestsPerDay(), 1.0)) return false;
        if (over(minuteKey(handle.name(), "tok"), c.getTokensPerMinute(), TOKEN_HEADROOM)) return false;
        return !over(dayKey(handle.name(), "tok"), c.getTokensPerDay(), TOKEN_HEADROOM);
    }

    private boolean over(String key, int limit, double share) {
        return limit > 0 && redis.read(key) >= (long) (limit * share);
    }

    /**
     * 429, 5xx, timeouts and connection failures: the default cooldown, or the provider's "try again in" hint.
     * Bad key or unknown model: the long cooldown. Anything else (a 400 for this request): no cooldown.
     */
    static Duration cooldownFor(Throwable error, Duration normal, Duration config) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof AuthenticationException || t instanceof ModelNotFoundException) return config;
            if (t instanceof RateLimitException) return retryAfter(t.getMessage()).orElse(normal);
            if (t instanceof InternalServerException || t instanceof TimeoutException) return normal;
            if (t instanceof HttpException http) {
                int status = http.statusCode();
                if (status == 401 || status == 403 || status == 404) return config;
                if (status == 429) return retryAfter(http.getMessage()).orElse(normal);
                if (status >= 500) return normal;
                return Duration.ZERO;
            }
            if (t instanceof InvalidRequestException) return Duration.ZERO;
        }
        // Connection refused, socket timeouts and anything unexpected: treat the provider as down for a while
        return normal;
    }

    /** Groq says e.g. "Please try again in 7.66s" or "in 1m30.5s". */
    static Optional<Duration> retryAfter(String message) {
        if (message == null) return Optional.empty();
        Matcher m = TRY_AGAIN.matcher(message);
        if (!m.find() || (m.group(1) == null && m.group(2) == null)) return Optional.empty();
        double seconds = m.group(1) == null ? 0 : Integer.parseInt(m.group(1)) * 60;
        if (m.group(2) != null) {
            double value = Double.parseDouble(m.group(2));
            seconds += "ms".equalsIgnoreCase(m.group(3)) ? value / 1000 : value;
        }
        Duration d = Duration.ofMillis((long) Math.ceil(seconds * 1000) + 1000);
        return Optional.of(d.compareTo(MAX_COOLDOWN) > 0 ? MAX_COOLDOWN : d);
    }

    static Throwable root(Throwable t) {
        Throwable r = t;
        while (r.getCause() != null && r.getCause() != r) r = r.getCause();
        return r;
    }

    static String cooldownKey(String name) {
        return "assistant:provider:" + name + ":cooldown";
    }

    static String minuteKey(String name, String what) {
        return "assistant:provider:" + name + ":" + what + ":m:" + (System.currentTimeMillis() / 60_000);
    }

    static String dayKey(String name, String what) {
        return "assistant:provider:" + name + ":" + what + ":d:" + LocalDate.now(ZONE).format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
