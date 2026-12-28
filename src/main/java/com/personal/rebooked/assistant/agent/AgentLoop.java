package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.assistant.provider.ProviderRouter;
import com.personal.rebooked.assistant.tools.ToolSupport;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One assistant turn (§25b): call the model, run the tools it asks for, feed the results back, and repeat until it
 * answers or assistant.max-tool-rounds is reached. Each round may go to a different provider: on a rate limit or an
 * outage before the first token, the next provider takes the same request. Prompts are never logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentLoop {
    static final Duration STREAM_WAIT = Duration.ofSeconds(90);
    static final String GAVE_UP = "Sorry, I couldn't finish that. Could you ask in a simpler way?";
    static final String EMPTY = "Sorry, I don't have an answer for that. Could you rephrase it?";

    private final ProviderRouter router;
    private final ToolCatalog tools;
    private final ConversationMemory memory;
    private final AssistantProperties properties;

    /** Thrown when no provider could take the request; the message is shown to the user. */
    public static class AssistantUnavailableException extends RuntimeException {
        public AssistantUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record Outcome(AssistantMessage reply, int rounds, TokenUsage usage, String lastProvider) {}

    /**
     * @param history the model-visible history, ending with the user's new message
     */
    public Outcome run(TurnContext ctx, String systemPrompt, List<ChatMessage> history, Set<ToolCatalog.Group> groups) {
        List<ToolSpecification> specs = tools.specs(groups);
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(systemPrompt));
        messages.addAll(history);
        StringBuilder shown = new StringBuilder();
        TokenUsage usage = null;
        String provider = null;
        int maxRounds = Math.max(1, properties.getMaxToolRounds());

        for (int round = 0; round < maxRounds; round++) {
            if (ctx.isCancelled()) break;
            boolean lastRound = round == maxRounds - 1;
            ChatRequest request = ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(lastRound ? List.of() : specs)
                    .build();
            Round result = callWithFallback(request, ctx, !shown.isEmpty());
            provider = result.handle().name();
            usage = add(usage, result.response().tokenUsage());
            AiMessage ai = result.response().aiMessage();

            String text = ai.text() == null ? "" : ai.text().trim();
            if (!text.isEmpty()) {
                if (!result.handle().streams()) ctx.emit("token", Map.of("text", (shown.isEmpty() ? "" : "\n\n") + text));
                if (!shown.isEmpty()) shown.append("\n\n");
                shown.append(text);
            }

            if (!ai.hasToolExecutionRequests()) {
                return new Outcome(finish(ctx, shown, ai), round + 1, usage, provider);
            }
            if (lastRound) break; // tool calls despite no tools offered: give up below

            messages.add(ai);
            memory.append(ctx.getSession(), AssistantMessage.Role.TOOL, null, ai, null, null, null);
            for (ToolExecutionRequest call : ai.toolExecutionRequests()) {
                ctx.emit("tool", Map.of("name", call.name(), "label", ToolCatalog.label(call.name()), "status", "running"));
                String output = execute(call, ctx, groups);
                ToolExecutionResultMessage resultMessage = ToolExecutionResultMessage.from(call, output);
                messages.add(resultMessage);
                memory.append(ctx.getSession(), AssistantMessage.Role.TOOL, null, resultMessage, null, null, null);
                ctx.emit("tool", Map.of("name", call.name(), "label", ToolCatalog.label(call.name()), "status", "done"));
            }
        }
        if (shown.isEmpty()) {
            shown.append(GAVE_UP);
            ctx.emit("token", Map.of("text", GAVE_UP));
        }
        return new Outcome(finish(ctx, shown, AiMessage.from(shown.toString())), maxRounds, usage, provider);
    }

    private AssistantMessage finish(TurnContext ctx, StringBuilder shown, AiMessage ai) {
        if (shown.isEmpty()) {
            String fallback = ctx.getBookIds().isEmpty() && ctx.getActionIds().isEmpty() ? EMPTY : "Here's what I found.";
            shown.append(fallback);
            ctx.emit("token", Map.of("text", fallback));
            ai = AiMessage.from(fallback);
        }
        return memory.append(ctx.getSession(), AssistantMessage.Role.ASSISTANT, shown.toString(), ai, null,
                ctx.getBookIds(), ctx.getActionIds());
    }

    /** Runs one tool call; unknown tools, tools outside this turn's groups and crashes come back as an error. */
    String execute(ToolExecutionRequest call, TurnContext ctx, Set<ToolCatalog.Group> groups) {
        Optional<ToolCatalog.Entry> entry = tools.find(call.name());
        if (entry.isEmpty() || !groups.contains(entry.get().group())) {
            return ToolSupport.error("There is no tool called " + call.name());
        }
        try {
            String result = entry.get().executor().execute(call, ctx);
            return result == null || result.isBlank() ? "{}" : result;
        } catch (Exception e) {
            log.warn("Assistant tool {} failed: {}", call.name(), e.toString());
            return ToolSupport.error("The tool failed: check the arguments and try once more");
        }
    }

    record Round(ChatResponse response, ProviderRouter.Handle handle) {}

    static TokenUsage add(TokenUsage total, TokenUsage more) {
        if (more == null) return total;
        return total == null ? more : total.add(more);
    }

    Round callWithFallback(ChatRequest request, TurnContext ctx, boolean separate) {
        List<ProviderRouter.Handle> providers = router.available();
        if (providers.isEmpty()) {
            throw new AssistantUnavailableException(router.anyConfigured()
                    ? "The assistant is busy right now. Please try again in a minute."
                    : "The assistant is offline right now.", null);
        }
        Throwable last = null;
        for (ProviderRouter.Handle handle : providers) {
            AtomicBoolean streamed = new AtomicBoolean(false);
            try {
                router.recordRequest(handle);
                ChatResponse response = handle.streams() ? stream(handle, request, ctx, streamed, separate)
                        : handle.chat().chat(request);
                router.recordUsage(handle, response.tokenUsage());
                return new Round(response, handle);
            } catch (Exception e) {
                Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                if (streamed.get()) {
                    // Half an answer is already on screen: switching providers would repeat or contradict it
                    throw new AssistantUnavailableException("The answer was cut off. Please try again.", cause);
                }
                router.recordFailure(handle, cause);
                last = cause;
            }
        }
        throw new AssistantUnavailableException("The assistant is busy right now. Please try again in a minute.", last);
    }

    /** separate: text from an earlier round is on screen, so start this round's text on a new paragraph. */
    private ChatResponse stream(ProviderRouter.Handle handle, ChatRequest request, TurnContext ctx,
                                AtomicBoolean streamed, boolean separate) throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        handle.streaming().chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
                if (token == null || token.isEmpty() || ctx.isCancelled()) return;
                boolean first = !streamed.getAndSet(true);
                ctx.emit("token", Map.of("text", first && separate ? "\n\n" + token : token));
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                done.complete(response);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });
        try {
            return done.get(STREAM_WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }
}
