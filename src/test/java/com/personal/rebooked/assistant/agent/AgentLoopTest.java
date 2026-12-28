package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.FakeRedis;
import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.assistant.provider.ProviderRouter;
import com.personal.rebooked.user.models.User;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentLoopTest {
    private final Map<String, ChatModel> chat = new HashMap<>();
    private final Map<String, StreamingChatModel> streaming = new HashMap<>();
    private final FakeRedis redis = new FakeRedis();
    private final ConversationMemory memory = mock(ConversationMemory.class);
    private final ToolCatalog catalog = mock(ToolCatalog.class);
    private final List<String[]> events = new ArrayList<>();
    private final List<ChatMessage> stored = new ArrayList<>();
    private TurnContext ctx;

    static final ToolSpecification SEARCH = ToolSpecification.builder().name("searchBooks").description("search").build();

    @BeforeEach
    void setUp() {
        User user = new User();
        user.setId("u1");
        AssistantSession session = new AssistantSession();
        session.setId("s1");
        ctx = new TurnContext(user, session, (event, data) -> events.add(new String[]{event, String.valueOf(data)}));
        when(memory.append(any(), any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            stored.add(inv.getArgument(3));
            AssistantMessage m = new AssistantMessage();
            m.setId("m" + stored.size());
            m.setRole(inv.getArgument(1));
            m.setText(inv.getArgument(2));
            return m;
        });
        when(catalog.specs(any())).thenReturn(List.of(SEARCH));
    }

    private AgentLoop loop(boolean streams, String... providers) {
        AssistantProperties p = new AssistantProperties();
        p.setProviders(List.of(providers));
        for (String name : providers) {
            AssistantProperties.Provider c = new AssistantProperties.Provider();
            c.setBaseUrl(name);
            c.setApiKey("key");
            c.setChatModel("model");
            c.setStreaming(streams);
            p.getProvider().put(name, c);
        }
        ProviderRouter router = new ProviderRouter(p, redis, new ProviderRouter.ModelFactory() {
            public ChatModel chat(AssistantProperties.Provider config, String model) {
                return chat.computeIfAbsent(config.getBaseUrl(), k -> mock(ChatModel.class));
            }

            public StreamingChatModel streaming(AssistantProperties.Provider config, String model) {
                return streaming.get(config.getBaseUrl());
            }
        });
        return new AgentLoop(router, catalog, memory, p);
    }

    private static ChatResponse reply(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).build();
    }

    private void tool(String name, ToolCatalog.Group group, ToolExecutor executor) {
        when(catalog.find(name)).thenReturn(Optional.of(new ToolCatalog.Entry(group, SEARCH, executor)));
    }

    @Test
    void aRateLimitedProviderHandsTheTurnToTheNextAndToolResultsGoBackToTheModel() {
        AgentLoop loop = loop(false, "groq", "cloudflare");
        when(chat.get("groq").chat(any(ChatRequest.class))).thenThrow(new RateLimitException("try again in 5s"));
        ToolExecutionRequest call = ToolExecutionRequest.builder().id("c1").name("searchBooks")
                .arguments("{\"query\":\"Achebe\"}").build();
        when(chat.get("cloudflare").chat(any(ChatRequest.class)))
                .thenReturn(reply(AiMessage.from(call)))
                .thenReturn(reply(AiMessage.from("I found Things Fall Apart for ₦2,500.")));
        List<Object> memoryIds = new ArrayList<>();
        tool("searchBooks", ToolCatalog.Group.DISCOVER, (request, memoryId) -> {
            memoryIds.add(memoryId);
            return "{\"books\":[{\"title\":\"Things Fall Apart\"}]}";
        });

        AgentLoop.Outcome outcome = loop.run(ctx, "system", List.of(UserMessage.from("Achebe books?")),
                EnumSet.of(ToolCatalog.Group.DISCOVER));

        assertThat(outcome.lastProvider()).isEqualTo("cloudflare");
        assertThat(outcome.rounds()).isEqualTo(2);
        assertThat(outcome.reply().getRole()).isEqualTo(AssistantMessage.Role.ASSISTANT);
        assertThat(outcome.reply().getText()).isEqualTo("I found Things Fall Apart for ₦2,500.");
        assertThat(memoryIds).containsExactly(ctx);  // tools get the turn context, never a model-supplied user
        assertThat(stored).hasSize(3);
        assertThat(stored.get(1)).isInstanceOf(ToolExecutionResultMessage.class);
        assertThat(((ToolExecutionResultMessage) stored.get(1)).text()).contains("Things Fall Apart");
        assertThat(events).extracting(e -> e[0]).containsExactly("tool", "tool", "token");
        assertThat(redis.exists("assistant:provider:groq:cooldown")).isTrue();
        verify(chat.get("groq"), times(1)).chat(any(ChatRequest.class));
    }

    @Test
    void aToolOutsideTheTurnsGroupsIsRefused() {
        AgentLoop loop = loop(false, "groq");
        ToolExecutor executor = mock(ToolExecutor.class);
        tool("proposeDeleteListing", ToolCatalog.Group.SELLER, executor);
        ToolExecutionRequest call = ToolExecutionRequest.builder().id("c1").name("proposeDeleteListing")
                .arguments("{}").build();

        String result = loop.execute(call, ctx, EnumSet.of(ToolCatalog.Group.DISCOVER));

        assertThat(result).contains("There is no tool called proposeDeleteListing");
        verifyNoInteractions(executor);
    }

    @Test
    void streamedTokensReachTheClientAsTheyArrive() {
        streaming.put("groq", new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("Hello ");
                handler.onPartialResponse("there");
                handler.onCompleteResponse(reply(AiMessage.from("Hello there")));
            }
        });
        AgentLoop loop = loop(true, "groq");

        AgentLoop.Outcome outcome = loop.run(ctx, "system", List.of(UserMessage.from("hi")),
                EnumSet.of(ToolCatalog.Group.DISCOVER));

        assertThat(outcome.reply().getText()).isEqualTo("Hello there");
        assertThat(events).extracting(e -> e[1]).containsExactly("{text=Hello }", "{text=there}");
    }

    @Test
    void aStreamThatBreaksMidAnswerIsNotRetriedElsewhere() {
        streaming.put("groq", new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("Half an ans");
                handler.onError(new RuntimeException("connection reset"));
            }
        });
        streaming.put("cloudflare", mock(StreamingChatModel.class));
        AgentLoop loop = loop(true, "groq", "cloudflare");

        assertThatThrownBy(() -> loop.run(ctx, "system", List.of(UserMessage.from("hi")),
                EnumSet.of(ToolCatalog.Group.DISCOVER)))
                .isInstanceOf(AgentLoop.AssistantUnavailableException.class)
                .hasMessageContaining("cut off");
        verifyNoInteractions(streaming.get("cloudflare"));
    }

    @Test
    void noProviderLeftMeansBusy() {
        AgentLoop loop = loop(false, "groq");
        redis.set("assistant:provider:groq:cooldown", "1", null);

        assertThatThrownBy(() -> loop.run(ctx, "system", List.of(UserMessage.from("hi")),
                EnumSet.of(ToolCatalog.Group.DISCOVER)))
                .isInstanceOf(AgentLoop.AssistantUnavailableException.class)
                .hasMessageContaining("busy");
    }
}
