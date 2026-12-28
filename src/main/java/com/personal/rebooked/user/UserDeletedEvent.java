package com.personal.rebooked.user;

/** Published after an account is deleted, so other modules can drop the user's data (e.g. assistant chats, §25). */
public record UserDeletedEvent(String userId) {
}
