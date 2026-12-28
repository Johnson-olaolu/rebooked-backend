package com.personal.rebooked.assistant.dto;

import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.file.models.File;

import java.util.Date;
import java.util.List;

/** A history row: books and actions are resolved so the UI can redraw the cards as they were. */
public record MessageView(String id, AssistantMessage.Role role, String text, List<File> images, List<Book> books,
                          List<ActionView> actions, Date createdAt) {
}
