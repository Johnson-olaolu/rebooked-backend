package com.personal.rebooked.assistant.agent;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The model's window must never start mid-turn or carry a tool call without its result (providers reject both). */
class ConversationMemoryTest {
    static ToolExecutionRequest call(String id) {
        return ToolExecutionRequest.builder().id(id).name("searchBooks").arguments("{}").build();
    }

    @Test
    void theWindowStartsAtAUserMessage() {
        ChatMessage orphanResult = ToolExecutionResultMessage.from(call("c0"), "{}");
        ChatMessage answer = AiMessage.from("Here you go");
        UserMessage user = UserMessage.from("thanks");
        assertThat(ConversationMemory.sanitize(List.of(orphanResult, answer, user, AiMessage.from("You're welcome"))))
                .containsExactly(user, AiMessage.from("You're welcome"));
    }

    @Test
    void aToolCallWithAllItsResultsIsKept() {
        UserMessage user = UserMessage.from("find Achebe");
        AiMessage calls = AiMessage.from(List.of(call("a"), call("b")));
        ChatMessage ra = ToolExecutionResultMessage.from(call("a"), "{}");
        ChatMessage rb = ToolExecutionResultMessage.from(call("b"), "{}");
        AiMessage answer = AiMessage.from("Found two");
        assertThat(ConversationMemory.sanitize(List.of(user, calls, ra, rb, answer)))
                .containsExactly(user, calls, ra, rb, answer);
    }

    @Test
    void aTurnThatCrashedBeforeAllResultsIsDropped() {
        UserMessage user = UserMessage.from("find Achebe");
        AiMessage calls = AiMessage.from(List.of(call("a"), call("b")));
        ChatMessage ra = ToolExecutionResultMessage.from(call("a"), "{}");
        UserMessage next = UserMessage.from("hello?");
        assertThat(ConversationMemory.sanitize(List.of(user, calls, ra, next))).containsExactly(user, next);
    }
}
