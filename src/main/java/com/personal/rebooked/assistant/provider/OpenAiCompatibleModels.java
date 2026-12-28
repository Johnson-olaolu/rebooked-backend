package com.personal.rebooked.assistant.provider;

import com.personal.rebooked.assistant.AssistantProperties;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;

/**
 * Groq, Cloudflare Workers AI and Ollama all speak the OpenAI chat API, so one client covers them. maxRetries is 0:
 * {@link ProviderRouter} moves to the next provider instead of retrying a rate-limited one.
 */
class OpenAiCompatibleModels implements ProviderRouter.ModelFactory {
    /** Ollama ignores the key, but the client wants one. */
    private static final String NO_KEY = "none";

    @Override
    public ChatModel chat(AssistantProperties.Provider config, String model) {
        return OpenAiChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(key(config))
                .modelName(model)
                .temperature(config.getTemperature())
                .timeout(config.getTimeout())
                .maxRetries(0)
                .build();
    }

    @Override
    public StreamingChatModel streaming(AssistantProperties.Provider config, String model) {
        return OpenAiStreamingChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(key(config))
                .modelName(model)
                .temperature(config.getTemperature())
                .timeout(config.getTimeout())
                .build();
    }

    private static String key(AssistantProperties.Provider config) {
        return config.getApiKey() == null || config.getApiKey().isBlank() ? NO_KEY : config.getApiKey();
    }
}
