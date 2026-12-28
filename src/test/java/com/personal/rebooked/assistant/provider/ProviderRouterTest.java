package com.personal.rebooked.assistant.provider;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.FakeRedis;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ProviderRouterTest {
    private static final Duration NORMAL = Duration.ofSeconds(60);
    private static final Duration CONFIG = Duration.ofMinutes(10);

    static AssistantProperties properties(String... names) {
        AssistantProperties p = new AssistantProperties();
        p.setProviders(List.of(names));
        for (String name : names) {
            AssistantProperties.Provider c = new AssistantProperties.Provider();
            c.setBaseUrl("http://" + name);
            c.setApiKey("key");
            c.setChatModel("model");
            p.getProvider().put(name, c);
        }
        return p;
    }

    static final ProviderRouter.ModelFactory MOCKS = new ProviderRouter.ModelFactory() {
        public ChatModel chat(AssistantProperties.Provider config, String model) {
            return mock(ChatModel.class);
        }

        public StreamingChatModel streaming(AssistantProperties.Provider config, String model) {
            return mock(StreamingChatModel.class);
        }
    };

    @Test
    void providersMissingAKeyOrModelAreSkippedButOllamaNeedsNoKey() {
        AssistantProperties p = properties("groq", "cloudflare", "ollama");
        p.getProvider().get("groq").setApiKey("");
        p.getProvider().get("ollama").setApiKey(null);
        p.getProvider().get("cloudflare").setChatModel(null);
        ProviderRouter router = new ProviderRouter(p, new FakeRedis(), MOCKS);
        assertThat(router.available()).extracting(ProviderRouter.Handle::name).containsExactly("ollama");
    }

    @Test
    void aRateLimitedProviderCoolsDownAndTheNextOneIsTried() {
        FakeRedis redis = new FakeRedis();
        ProviderRouter router = new ProviderRouter(properties("groq", "cloudflare"), redis, MOCKS);
        ProviderRouter.Handle groq = router.available().get(0);

        Duration cooldown = router.recordFailure(groq, new RateLimitException("Rate limit reached. Please try again in 7.5s."));

        assertThat(cooldown).isEqualTo(Duration.ofMillis(8500));
        assertThat(router.available()).extracting(ProviderRouter.Handle::name).containsExactly("cloudflare");
    }

    @Test
    void aBadRequestDoesNotCoolTheProviderDown() {
        ProviderRouter router = new ProviderRouter(properties("groq"), new FakeRedis(), MOCKS);
        router.recordFailure(router.available().get(0), new InvalidRequestException("bad tool schema"));
        assertThat(router.available()).hasSize(1);
    }

    @Test
    void aSpentDailyTokenBudgetTakesTheProviderOutOfRotation() {
        AssistantProperties p = properties("groq", "cloudflare");
        p.getProvider().get("groq").setTokensPerDay(1000);
        ProviderRouter router = new ProviderRouter(p, new FakeRedis(), MOCKS);
        ProviderRouter.Handle groq = router.available().get(0);

        router.recordUsage(groq, new TokenUsage(800, 100));
        assertThat(router.available()).hasSize(2);
        router.recordUsage(groq, new TokenUsage(40, 10));   // 950 = 95% of the budget
        assertThat(router.available()).extracting(ProviderRouter.Handle::name).containsExactly("cloudflare");
    }

    @Test
    void cooldownsByKindOfFailure() {
        assertThat(ProviderRouter.cooldownFor(new AuthenticationException("bad key"), NORMAL, CONFIG)).isEqualTo(CONFIG);
        assertThat(ProviderRouter.cooldownFor(new HttpException(404, "model not found"), NORMAL, CONFIG)).isEqualTo(CONFIG);
        assertThat(ProviderRouter.cooldownFor(new HttpException(503, "down"), NORMAL, CONFIG)).isEqualTo(NORMAL);
        assertThat(ProviderRouter.cooldownFor(new HttpException(400, "bad"), NORMAL, CONFIG)).isZero();
        assertThat(ProviderRouter.cooldownFor(new RuntimeException(new ConnectException("refused")), NORMAL, CONFIG))
                .isEqualTo(NORMAL);
        assertThat(ProviderRouter.cooldownFor(new RateLimitException("slow down"), NORMAL, CONFIG)).isEqualTo(NORMAL);
    }

    @Test
    void retryAfterHints() {
        assertThat(ProviderRouter.retryAfter("Please try again in 1m30.5s")).contains(Duration.ofMillis(91500));
        assertThat(ProviderRouter.retryAfter("Please try again in 450ms")).contains(Duration.ofMillis(1450));
        assertThat(ProviderRouter.retryAfter("Please try again in 2h")).isEmpty();
        assertThat(ProviderRouter.retryAfter("try again in 59m")).contains(ProviderRouter.MAX_COOLDOWN);
        assertThat(ProviderRouter.retryAfter(null)).isEmpty();
    }
}
