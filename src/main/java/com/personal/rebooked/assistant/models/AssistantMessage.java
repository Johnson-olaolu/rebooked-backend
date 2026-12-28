package com.personal.rebooked.assistant.models;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * A stored assistant message. llm is the LangChain4j message the model sees; the other fields are what the chat UI
 * shows. TOOL rows (tool calls and their results) are model-only and never listed to the user.
 */
@Data
@Document("assistant_message")
@CompoundIndex(name = "session_seq", def = "{'sessionId': 1, 'seq': -1}")
public class AssistantMessage {
    public enum Role { USER, ASSISTANT, TOOL, NOTE }

    @Id
    private String id;

    private String sessionId;

    private String userId;

    /** Order within the session; createdAt can tie within a turn. */
    private long seq;

    private Role role;

    /** What the user typed or the assistant answered; for a NOTE, the note. */
    private String text;

    /** Uploaded image file ids (USER). */
    private List<String> fileIds = new ArrayList<>();

    /** Books shown as cards during the turn (ASSISTANT). */
    private List<String> bookIds = new ArrayList<>();

    /** Pending actions proposed during the turn (ASSISTANT), or the one a NOTE is about. */
    private List<String> actionIds = new ArrayList<>();

    /** Serialized LangChain4j ChatMessage; null for rows the model never sees. */
    @JsonIgnore
    private String llm;

    @CreatedDate
    private Date createdAt;
}
