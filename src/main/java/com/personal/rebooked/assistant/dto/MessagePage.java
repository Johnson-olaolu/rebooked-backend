package com.personal.rebooked.assistant.dto;

import java.util.List;

/** Oldest first. nextBefore is the cursor for older messages; null when there are none. */
public record MessagePage(List<MessageView> content, String nextBefore) {
}
