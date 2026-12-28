package com.personal.rebooked.assistant.agent;

import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.user.models.User;
import lombok.Getter;

import java.util.*;

/**
 * Everything a tool needs for one turn. Passed to tools as their @ToolMemoryId argument, so the caller's identity
 * always comes from the authenticated request and never from the model.
 */
@Getter
public class TurnContext {
    private final User user;
    private final AssistantSession session;
    private final EventSink sink;
    private final LinkedHashSet<String> bookIds = new LinkedHashSet<>();
    private final List<String> actionIds = new ArrayList<>();
    private volatile boolean cancelled = false;

    public TurnContext(User user, AssistantSession session, EventSink sink) {
        this.user = user;
        this.session = session;
        this.sink = sink;
    }

    public String userId() {
        return user.getId();
    }

    public void emit(String event, Object data) {
        sink.send(event, data);
    }

    /** Book cards for the UI, rendered from real data rather than the model's text. */
    public void showBooks(List<Book> books) {
        List<Book> fresh = books.stream().filter(b -> b != null && bookIds.add(b.getId())).toList();
        if (!fresh.isEmpty()) emit("books", Map.of("items", fresh));
    }

    public void addAction(String actionId) {
        actionIds.add(actionId);
    }

    public void cancel() {
        cancelled = true;
    }
}
