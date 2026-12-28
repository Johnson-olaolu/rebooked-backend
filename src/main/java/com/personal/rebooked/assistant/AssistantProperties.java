package com.personal.rebooked.assistant;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The assistant's settings (API_CHANGES.md §25). Providers are OpenAI-compatible endpoints tried in the order of
 * {@link #providers}; one without an api key (except ollama) or a chat model is skipped.
 */
@Data
@ConfigurationProperties(prefix = "assistant")
public class AssistantProperties {
    /** Provider names in the order they're tried, e.g. groq,cloudflare. */
    private List<String> providers = new ArrayList<>(List.of("groq", "cloudflare"));
    private Map<String, Provider> provider = new LinkedHashMap<>();

    private int userMessagesPerMinute = 10;
    private int userDailyMessages = 40;
    /** Model-visible history: the last N stored messages (plus the session summary). */
    private int windowMessages = 12;
    /** Summarise older turns once a session has this many more messages than the last summary covered. */
    private int summaryAfter = 24;
    private int maxToolRounds = 6;
    private int maxImages = 4;
    private int maxMessageLength = 2000;
    private Duration streamTimeout = Duration.ofSeconds(120);
    private Duration sessionRetention = Duration.ofDays(180);
    private Duration uploadRetention = Duration.ofDays(30);
    private Duration actionTtl = Duration.ofMinutes(30);
    /** Default cooldown after a 429/5xx when the provider gives no retry-after. */
    private Duration providerCooldown = Duration.ofSeconds(60);
    /** Cooldown after an auth or unknown-model error: a config problem, so try again rarely. */
    private Duration providerConfigCooldown = Duration.ofMinutes(10);

    @Data
    public static class Provider {
        private String baseUrl;
        private String apiKey;
        private String chatModel;
        /** Blank when this provider has no vision model. */
        private String visionModel;
        /** false = blocking calls for tool rounds; the reply then arrives as one token event. */
        private boolean streaming = true;
        private double temperature = 0.3;
        private Duration timeout = Duration.ofSeconds(30);
        /** Free-tier budgets for this provider (0 = unknown, not enforced). Shared by every user. */
        private int requestsPerMinute;
        private int requestsPerDay;
        private int tokensPerMinute;
        private int tokensPerDay;
    }
}
