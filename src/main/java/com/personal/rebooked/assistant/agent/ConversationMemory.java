package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.assistant.models.AssistantSession;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.*;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Stored messages for a session (§25e). Every message is kept for the history view; the model only sees the last
 * assistant.window-messages of them, cleaned up so a tool call never arrives without its result.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConversationMemory {
    public static final String NOTE_PREFIX = "[Automatic note from Rebooked, not typed by the user] ";

    private final MongoTemplate mongoTemplate;
    private final AssistantProperties properties;

    public AssistantMessage append(AssistantSession session, AssistantMessage.Role role, String text, ChatMessage llm,
                                   List<String> fileIds, Collection<String> bookIds, List<String> actionIds) {
        long seq = nextSeq(session.getId());
        AssistantMessage message = new AssistantMessage();
        message.setSessionId(session.getId());
        message.setUserId(session.getUserId());
        message.setSeq(seq);
        message.setRole(role);
        message.setText(text);
        if (fileIds != null) message.setFileIds(new ArrayList<>(fileIds));
        if (bookIds != null) message.setBookIds(new ArrayList<>(bookIds));
        if (actionIds != null) message.setActionIds(new ArrayList<>(actionIds));
        message.setLlm(llm == null ? null : ChatMessageSerializer.messageToJson(llm));
        session.setMessageCount((int) seq);
        return mongoTemplate.insert(message);
    }

    /** A note the model sees as a user-side message, e.g. that an action was confirmed. */
    public AssistantMessage note(AssistantSession session, String text, String actionId) {
        return append(session, AssistantMessage.Role.NOTE, text, UserMessage.from(NOTE_PREFIX + text), null, null,
                actionId == null ? null : List.of(actionId));
    }

    /** Atomically bumps the session's message counter and last-message time; the new count is the message's seq. */
    long nextSeq(String sessionId) {
        AssistantSession updated = mongoTemplate.findAndModify(
                Query.query(where("_id").is(sessionId)),
                new Update().inc("messageCount", 1).set("lastMessageAt", new Date()),
                FindAndModifyOptions.options().returnNew(true),
                AssistantSession.class);
        if (updated == null) throw new IllegalStateException("Session " + sessionId + " no longer exists");
        return updated.getMessageCount();
    }

    /** The model-visible history, oldest first. */
    public List<ChatMessage> window(String sessionId) {
        Query query = Query.query(where("sessionId").is(sessionId).and("llm").ne(null))
                .with(Sort.by(Sort.Direction.DESC, "seq"))
                .limit(properties.getWindowMessages());
        query.fields().include("llm", "seq");
        List<AssistantMessage> rows = new ArrayList<>(mongoTemplate.find(query, AssistantMessage.class));
        Collections.reverse(rows);
        List<ChatMessage> messages = new ArrayList<>();
        for (AssistantMessage row : rows) {
            try {
                messages.add(ChatMessageDeserializer.messageFromJson(row.getLlm()));
            } catch (Exception e) {
                log.warn("Skipping an unreadable assistant message in session {}", sessionId);
            }
        }
        return sanitize(messages);
    }

    /** Text of messages after the summary and before the window, for summarising. */
    public List<AssistantMessage> between(String sessionId, long afterSeq, long upToSeq) {
        Query query = Query.query(where("sessionId").is(sessionId).and("seq").gt(afterSeq).lte(upToSeq)
                        .and("role").in(AssistantMessage.Role.USER, AssistantMessage.Role.ASSISTANT))
                .with(Sort.by(Sort.Direction.ASC, "seq"));
        return mongoTemplate.find(query, AssistantMessage.class);
    }

    /**
     * Starts at a user message, and drops an AI message whose tool calls aren't all answered right after it (a turn
     * that crashed half way), together with its partial results. Providers reject either.
     */
    static List<ChatMessage> sanitize(List<ChatMessage> input) {
        int start = 0;
        while (start < input.size() && !(input.get(start) instanceof UserMessage)) start++;
        List<ChatMessage> out = new ArrayList<>();
        int i = start;
        while (i < input.size()) {
            ChatMessage m = input.get(i);
            if (m instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                Set<String> wanted = new HashSet<>();
                for (ToolExecutionRequest r : ai.toolExecutionRequests()) wanted.add(r.id());
                List<ChatMessage> results = new ArrayList<>();
                int j = i + 1;
                while (j < input.size() && input.get(j) instanceof ToolExecutionResultMessage result) {
                    results.add(result);
                    wanted.remove(result.id());
                    j++;
                }
                if (wanted.isEmpty()) {
                    out.add(ai);
                    out.addAll(results);
                }
                i = j;
            } else if (m instanceof ToolExecutionResultMessage) {
                i++; // orphaned result
            } else {
                out.add(m);
                i++;
            }
        }
        return out;
    }
}
