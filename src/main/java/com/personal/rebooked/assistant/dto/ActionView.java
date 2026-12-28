package com.personal.rebooked.assistant.dto;

import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.assistant.models.PendingAction;

import java.util.Date;
import java.util.Map;

/** A confirm card: the SSE "action" event, the confirm/cancel responses and the history view. */
public record ActionView(String id, ActionType type, PendingAction.Status status, String summary,
                         Map<String, Object> preview, Map<String, Object> result, Date expiresAt, Date createdAt) {
    public static ActionView of(PendingAction a) {
        return new ActionView(a.getId(), a.getType(), a.effectiveStatus(), a.getSummary(), a.getPreview(),
                a.getResult(), a.getExpiresAt(), a.getCreatedAt());
    }
}
