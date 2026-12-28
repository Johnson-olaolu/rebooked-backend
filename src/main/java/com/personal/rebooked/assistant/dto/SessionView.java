package com.personal.rebooked.assistant.dto;

import com.personal.rebooked.assistant.models.AssistantSession;

import java.util.Date;

public record SessionView(String id, String title, boolean pinned, int messageCount, Date lastMessageAt,
                          Date createdAt) {
    public static SessionView of(AssistantSession s) {
        return new SessionView(s.getId(), s.getTitle(), s.isPinned(), s.getMessageCount(), s.getLastMessageAt(),
                s.getCreatedAt());
    }
}
