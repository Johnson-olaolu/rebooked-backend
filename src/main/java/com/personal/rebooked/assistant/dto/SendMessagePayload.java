package com.personal.rebooked.assistant.dto;

import java.util.List;

/** POST /assistant/sessions/{id}/messages */
public record SendMessagePayload(String text, List<String> fileIds) {
}
