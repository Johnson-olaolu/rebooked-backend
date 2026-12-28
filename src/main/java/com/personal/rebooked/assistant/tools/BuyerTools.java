package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.book.BookService;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.book.saved.SavedBookService;
import com.personal.rebooked.book.saved.SavedBooksPage;
import com.personal.rebooked.book.views.BookViews;
import com.personal.rebooked.conversation.ConversationService;
import com.personal.rebooked.conversation.dto.ConversationBookView;
import com.personal.rebooked.conversation.dto.ConversationPage;
import com.personal.rebooked.conversation.dto.ConversationView;
import com.personal.rebooked.utils.Constants;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.personal.rebooked.assistant.tools.ToolSupport.*;

/** Buying: saved books, history, messaging sellers. Always offered. */
@Component
@RequiredArgsConstructor
public class BuyerTools {
    static final int MESSAGE_MAX = 1000;

    private final BookService bookService;
    private final SavedBookService savedBookService;
    private final BookViews bookViews;
    private final ConversationService conversationService;
    private final ActionService actions;

    @Tool("The user's saved books.")
    public String mySavedBooks(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            SavedBooksPage page = savedBookService.list(ctx.userId(), 0, MAX_BOOKS);
            ctx.showBooks(page.content());
            return Map.of("total", page.totalElements(), "books", compact(page.content()));
        });
    }

    @Tool("Books the user viewed recently, newest first.")
    public String myRecentlyViewed(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            List<Book> books = bookService.recentlyViewed(ctx.getUser(), bookViews.recentIds(ctx.userId()));
            ctx.showBooks(books.stream().limit(MAX_BOOKS).toList());
            return Map.of("books", compact(books));
        });
    }

    @Tool("Propose saving a book to the user's list, or removing it (save=false). The user confirms on a card.")
    public String proposeSaveBook(@ToolMemoryId TurnContext ctx, @P("book id") String bookId,
                                  @P(value = "false to remove it from saved books", required = false) Boolean save) {
        return safely(() -> {
            Book book = bookService.findVisible(bookId, ctx.getUser());
            boolean saving = !Boolean.FALSE.equals(save);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", book.getId());
            return actions.propose(ctx, saving ? ActionType.SAVE_BOOK : ActionType.UNSAVE_BOOK, "book:" + book.getId(),
                    args, (saving ? "Save “" : "Remove from saved: “") + book.getTitle() + "”",
                    preview(book.getTitle(), coverUrl(book), "Price", price(book)));
        });
    }

    @Tool("Propose sending the seller of a book a chat message from the user. The user confirms on a card.")
    public String proposeMessageSeller(@ToolMemoryId TurnContext ctx, @P("book id") String bookId,
                                       @P("the message, written as the user, polite and short") String message) {
        return safely(() -> {
            if (isBlank(message)) return error("Write the message first");
            String body = message.trim().length() > MESSAGE_MAX ? message.trim().substring(0, MESSAGE_MAX) : message.trim();
            Book book = bookService.findVisible(bookId, ctx.getUser());
            if (book.getUser() != null && ctx.userId().equals(book.getUser().getId())) {
                return error("This is the user's own listing");
            }
            if (book.getStatus() != Constants.BookStatus.ACTIVE) return error("This book is no longer available");
            String seller = book.getSeller() == null ? "the seller" : book.getSeller().userName();
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", book.getId());
            args.put("message", body);
            return actions.propose(ctx, ActionType.MESSAGE_SELLER, "book:" + book.getId(), args,
                    "Message " + seller + " about “" + book.getTitle() + "”",
                    preview(book.getTitle(), coverUrl(book), "To", seller, "Message", body));
        });
    }

    @Tool("The user's chats with buyers and sellers, with unread counts.")
    public String myConversations(@ToolMemoryId TurnContext ctx,
                                  @P(value = "ALL, UNREAD, SELLING or BUYING", required = false) String filter) {
        return safely(() -> {
            ConversationPage page = conversationService.list(ctx.userId(), isBlank(filter) ? "ALL" : upper(filter),
                    null, 0, 10);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (ConversationView c : page.content()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("with", c.other() == null ? null : c.other().userName());
                row.put("unread", c.unread());
                row.put("books", c.books() == null ? List.of()
                        : c.books().stream().map(ConversationBookView::title).filter(Objects::nonNull).toList());
                if (c.lastMessage() != null) row.put("lastMessage", c.lastMessage().getPreview());
                rows.add(row);
            }
            return Map.of("unreadTotal", conversationService.unreadTotal(ctx.userId()), "conversations", rows);
        });
    }
}
