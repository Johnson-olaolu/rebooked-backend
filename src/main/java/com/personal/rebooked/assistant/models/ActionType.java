package com.personal.rebooked.assistant.models;

/** Every change the assistant can propose. Each maps to one existing service call in ActionExecutor. */
public enum ActionType {
    SAVE_BOOK,
    UNSAVE_BOOK,
    MESSAGE_SELLER,
    CREATE_LISTING,
    UPDATE_LISTING,
    CHANGE_LISTING_STATUS,
    DELETE_LISTING,
    UPDATE_PROFILE,
    NOTIFICATION_PREFERENCE,
    RATE_SELLER
}
