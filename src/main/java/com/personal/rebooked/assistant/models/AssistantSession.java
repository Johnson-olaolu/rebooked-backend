package com.personal.rebooked.assistant.models;

import lombok.Data;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** One assistant chat (§25). Deleted with its messages and actions after assistant.session-retention of silence. */
@Data
@Document("assistant_session")
@CompoundIndex(name = "user_last_message", def = "{'userId': 1, 'pinned': -1, 'lastMessageAt': -1}")
public class AssistantSession {
    @Id
    private String id;

    private String userId;

    private String title;

    private boolean pinned = false;

    private int messageCount = 0;

    /** A short summary of the turns older than the model's window; null until the session is long. */
    private String summary;

    /** How many stored messages the summary covers. */
    private int summarizedCount = 0;

    private Date lastMessageAt;

    @CreatedDate
    private Date createdAt;
}
