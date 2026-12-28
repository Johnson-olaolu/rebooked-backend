package com.personal.rebooked.assistant.dto;

/** PATCH /assistant/sessions/{id}: null = keep. */
public record UpdateSessionPayload(String title, Boolean pinned) {
}
