package com.personal.rebooked.assistant.agent;

/** Where a turn's events go: the SSE stream in production, a list in tests. Must not throw. */
public interface EventSink {
    void send(String event, Object data);
}
