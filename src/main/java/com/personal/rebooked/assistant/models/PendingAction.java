package com.personal.rebooked.assistant.models;

import lombok.Data;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A change the assistant proposed (§25d). Nothing happens until the owner confirms it; then ActionExecutor runs the
 * real service call once. A PENDING action past expiresAt reads as EXPIRED.
 */
@Data
@Document("assistant_action")
@CompoundIndex(name = "session_created", def = "{'sessionId': 1, 'createdAt': -1}")
public class PendingAction {
    public enum Status { PENDING, EXECUTING, EXECUTED, CANCELLED, SUPERSEDED, FAILED, EXPIRED }

    @Id
    private String id;

    private String sessionId;

    private String userId;

    private ActionType type;

    /** What a newer proposal of the same type replaces, e.g. "book:<id>"; null = never superseded. */
    private String targetKey;

    private Map<String, Object> args = new LinkedHashMap<>();

    /** One line for the confirm card, e.g. "List “Purple Hibiscus” for ₦3,000". */
    private String summary;

    /** What the confirm card shows: { title, imageUrl?, rows: [{label, value}] }. */
    private Map<String, Object> preview = new LinkedHashMap<>();

    private Status status = Status.PENDING;

    /** Set when executed or failed: { message, bookId?, conversationId?, errors? }. */
    private Map<String, Object> result;

    private Date expiresAt;

    private Date decidedAt;

    @CreatedDate
    private Date createdAt;

    /** EXPIRED when still pending after expiresAt. */
    public Status effectiveStatus() {
        if (status == Status.PENDING && expiresAt != null && expiresAt.before(new Date())) return Status.EXPIRED;
        return status;
    }
}
