package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.book.BookService;
import com.personal.rebooked.book.dto.QuerySoldBooksDTO;
import com.personal.rebooked.book.dto.ShelfResponse;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.conversation.dto.ChatBuyer;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.file.FileService;
import com.personal.rebooked.file.models.File;
import com.personal.rebooked.utils.Constants;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.personal.rebooked.assistant.tools.ToolSupport.*;

/** Selling: the user's own listings. Offered when the turn is about selling (see ToolCatalog). */
@Component
@RequiredArgsConstructor
public class SellerTools {
    static final int MAX_IMAGES = 6;

    private final BookService bookService;
    private final FileService fileService;
    private final CategoryLookup categories;
    private final ActionService actions;

    @Tool("The user's own listings. status: ACTIVE, DRAFT, INACTIVE or SOLD; omit for all.")
    public String myListings(@ToolMemoryId TurnContext ctx, @P(value = "status filter", required = false) String status) {
        return safely(() -> {
            ShelfResponse shelf = bookService.shelf(ctx.getUser(), isBlank(status) ? null : bookStatus(status), 0, MAX_BOOKS);
            ctx.showBooks(shelf.content());
            return Map.of("counts", shelf.counts(), "total", shelf.totalElements(), "books", compact(shelf.content()));
        });
    }

    @Tool("Books the user sold. period: LAST_WEEK, LAST_TWO_WEEKS, LAST_MONTH, LAST_SIX_MONTHS or LAST_YEAR.")
    public String mySoldBooks(@ToolMemoryId TurnContext ctx, @P(value = "period, default LAST_MONTH", required = false) String period) {
        return safely(() -> {
            Constants.TimeQuery time = isBlank(period) ? Constants.TimeQuery.LAST_MONTH
                    : Constants.TimeQuery.valueOf(upper(period));
            List<Book> sold = bookService.getSoldBooks(new QuerySoldBooksDTO(ctx.userId(), time));
            return Map.of("count", sold.size(), "books", compact(sold));
        });
    }

    @Tool("People who chatted with the user about one of their listings: the buyers it can be marked as sold to.")
    public String chatBuyers(@ToolMemoryId TurnContext ctx, @P("book id") String bookId) {
        return safely(() -> bookService.chatBuyers(ctx.getUser(), bookId).stream()
                .map(b -> Map.of("buyerId", b.userId(), "name", Objects.toString(b.userName(), "")))
                .toList());
    }

    @Tool("Propose a new listing. Use details the user gave or read from their photo; never invent a price. "
            + "Publishing needs author, condition, price (or free), a category and at least one photo; "
            + "without them use publish=false for a draft. The user confirms on a card.")
    public String proposeListing(@ToolMemoryId TurnContext ctx,
                                 @P("book title") String title,
                                 @P(value = "author names, comma-separated", required = false) String authors,
                                 @P(value = "price in naira", required = false) Double price,
                                 @P(value = "true if giving it away free", required = false) Boolean isFree,
                                 @P(value = "NEW, LIKE_NEW, GOOD or FAIR", required = false) String condition,
                                 @P(value = "ISBN", required = false) String isbn,
                                 @P(value = "short description, at most 600 characters", required = false) String description,
                                 @P(value = "category names, comma-separated", required = false) String categoryNames,
                                 @P(value = "imageFileIds from the [Photo …] notes in this chat, comma-separated, cover first; never ask the user for ids, ask them to send a photo", required = false) String imageFileIds,
                                 @P(value = "true to publish now, false for a draft", required = false) Boolean publish) {
        return safely(() -> {
            if (isBlank(title)) return error("The title is needed");
            List<String> missingCategories = new ArrayList<>();
            List<String> categoryList = splitList(categoryNames);
            categories.ids(categoryList, missingCategories);
            if (!missingCategories.isEmpty()) {
                return Map.of("error", "Unknown categories: " + missingCategories, "categories", categories.names());
            }
            List<String> images = ownedImages(ctx, splitList(imageFileIds));
            String cond = isBlank(condition) ? null : upper(condition);
            if (cond != null && !List.of("NEW", "LIKE_NEW", "GOOD", "FAIR").contains(cond)) {
                return error("Condition must be NEW, LIKE_NEW, GOOD or FAIR");
            }
            if (price != null && price < 0) return error("Price can't be negative");
            String desc = isBlank(description) ? null : description.trim();
            if (desc != null && desc.length() > 600) desc = desc.substring(0, 600);
            boolean live = Boolean.TRUE.equals(publish);
            if (live) {
                List<String> missing = missingToPublish(splitList(authors), cond, price, isFree, categoryList, images);
                if (!missing.isEmpty()) {
                    return Map.of("error", "Can't publish yet; missing: " + String.join(", ", missing),
                            "next", "Ask the user for these (photos are added with the camera button in the chat), "
                                    + "or offer to save it as a draft now.",
                            "categories", categories.names());
                }
            }

            Map<String, Object> args = new LinkedHashMap<>();
            args.put("title", title.trim());
            args.put("authors", splitList(authors));
            args.put("price", Boolean.TRUE.equals(isFree) ? null : price);
            args.put("isFree", Boolean.TRUE.equals(isFree));
            args.put("condition", cond);
            args.put("isbn", isBlank(isbn) ? null : isbn.trim());
            args.put("description", desc);
            args.put("categories", categoryList);
            args.put("imageFileIds", images);
            args.put("publish", live);

            String priceText = Boolean.TRUE.equals(isFree) ? "Free" : naira(price);
            String cover = images.isEmpty() ? null : fileService.getFileById(images.get(0)).getUrl();
            return actions.propose(ctx, ActionType.CREATE_LISTING, "listing:" + title.trim().toLowerCase(Locale.ROOT),
                    args,
                    (live ? "List “" : "Save a draft of “") + title.trim() + "”" + (priceText == null ? "" : " for " + priceText),
                    preview(title.trim(), cover,
                            "Authors", String.join(", ", splitList(authors)),
                            "Price", priceText,
                            "Condition", cond,
                            "Categories", String.join(", ", categoryList),
                            "ISBN", args.get("isbn"),
                            "Description", desc,
                            "Photos", images.isEmpty() ? null : images.size(),
                            "Status", live ? "Published" : "Draft"));
        });
    }

    @Tool("Propose changes to one of the user's listings; only pass the fields that change. The user confirms on a card.")
    public String proposeListingUpdate(@ToolMemoryId TurnContext ctx,
                                       @P("book id") String bookId,
                                       @P(value = "new title", required = false) String title,
                                       @P(value = "new price in naira", required = false) Double price,
                                       @P(value = "true to make it free, false to charge", required = false) Boolean isFree,
                                       @P(value = "NEW, LIKE_NEW, GOOD or FAIR", required = false) String condition,
                                       @P(value = "new ISBN", required = false) String isbn,
                                       @P(value = "new description", required = false) String description,
                                       @P(value = "new category names, comma-separated", required = false) String categoryNames) {
        return safely(() -> {
            Book book = ownBook(ctx, bookId);
            String cond = isBlank(condition) ? null : upper(condition);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", book.getId());
            args.put("title", isBlank(title) ? null : title.trim());
            args.put("price", price);
            args.put("isFree", isFree);
            args.put("condition", cond);
            args.put("isbn", isBlank(isbn) ? null : isbn.trim());
            args.put("description", isBlank(description) ? null : description.trim());
            List<String> categoryList = splitList(categoryNames);
            if (!categoryList.isEmpty()) args.put("categories", categoryList);
            if (args.values().stream().filter(Objects::nonNull).count() <= 1) return error("Nothing to change");
            return actions.propose(ctx, ActionType.UPDATE_LISTING, "book:" + book.getId(), args,
                    "Update “" + book.getTitle() + "”",
                    preview(book.getTitle(), coverUrl(book),
                            "Title", args.get("title"),
                            "Price", Boolean.TRUE.equals(isFree) ? "Free" : naira(price),
                            "Condition", cond,
                            "ISBN", args.get("isbn"),
                            "Description", args.get("description"),
                            "Categories", categoryList.isEmpty() ? null : String.join(", ", categoryList)));
        });
    }

    @Tool("Propose changing a listing's status: ACTIVE (publish or relist), INACTIVE (hide) or SOLD. "
            + "SOLD needs the buyerId from chatBuyers. The user confirms on a card.")
    public String proposeListingStatus(@ToolMemoryId TurnContext ctx, @P("book id") String bookId,
                                       @P("ACTIVE, INACTIVE or SOLD") String status,
                                       @P(value = "buyer id from chatBuyers, for SOLD", required = false) String buyerId) {
        return safely(() -> {
            Book book = ownBook(ctx, bookId);
            Constants.BookStatus target = bookStatus(status);
            String buyerName = null;
            if (target == Constants.BookStatus.SOLD) {
                List<ChatBuyer> buyers = bookService.chatBuyers(ctx.getUser(), book.getId());
                Optional<ChatBuyer> buyer = buyers.stream().filter(b -> b.userId().equals(buyerId)).findFirst();
                if (buyer.isEmpty()) {
                    return Map.of("error", "Pick the buyer from the people who chatted about this book",
                            "buyers", buyers.stream().map(b -> Map.of("buyerId", b.userId(),
                                    "name", Objects.toString(b.userName(), ""))).toList());
                }
                buyerName = buyer.get().userName();
            }
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", book.getId());
            args.put("status", target.name());
            args.put("buyerId", target == Constants.BookStatus.SOLD ? buyerId : null);
            String summary = switch (target) {
                case SOLD -> "Mark “" + book.getTitle() + "” as sold to " + buyerName;
                case ACTIVE -> "Publish “" + book.getTitle() + "”";
                case INACTIVE -> "Hide “" + book.getTitle() + "” from the shop";
                case DRAFT -> "Move “" + book.getTitle() + "” to drafts";
            };
            return actions.propose(ctx, ActionType.CHANGE_LISTING_STATUS, "book:" + book.getId(), args, summary,
                    preview(book.getTitle(), coverUrl(book), "Now", book.getStatus().name(), "New status",
                            target.name(), "Buyer", buyerName));
        });
    }

    @Tool("Propose deleting one of the user's listings. The user confirms on a card.")
    public String proposeDeleteListing(@ToolMemoryId TurnContext ctx, @P("book id") String bookId) {
        return safely(() -> {
            Book book = ownBook(ctx, bookId);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", book.getId());
            return actions.propose(ctx, ActionType.DELETE_LISTING, "book:" + book.getId(), args,
                    "Delete “" + book.getTitle() + "”",
                    preview(book.getTitle(), coverUrl(book), "Status", book.getStatus().name(), "Price", price(book)));
        });
    }

    /** BookService's publish rules, checked up front so the user isn't shown a card that can only fail. */
    static List<String> missingToPublish(List<String> authors, String condition, Double price, Boolean isFree,
                                         List<String> categories, List<String> images) {
        List<String> missing = new ArrayList<>();
        if (authors.isEmpty()) missing.add("author");
        if (condition == null) missing.add("condition");
        if (!Boolean.TRUE.equals(isFree) && (price == null || price <= 0)) missing.add("price");
        if (categories.isEmpty()) missing.add("category");
        if (images.isEmpty()) missing.add("photo");
        return missing;
    }

    private Book ownBook(TurnContext ctx, String bookId) {
        if (isBlank(bookId)) throw new IllegalArgumentException("Which book? Give its id.");
        Book book = bookService.findById(bookId.trim());
        if (book.getUser() == null || !ctx.userId().equals(book.getUser().getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "That isn't one of the user's listings");
        }
        return book;
    }

    /** Only images this user uploaded; others are dropped silently. */
    private List<String> ownedImages(TurnContext ctx, List<String> ids) {
        List<String> owned = new ArrayList<>();
        for (String id : ids) {
            if (owned.size() >= MAX_IMAGES) break;
            try {
                File file = fileService.getFileById(id);
                if (FileService.isOwnedBy(file, ctx.userId()) && !owned.contains(id)) owned.add(id);
            } catch (Exception ignored) {
                // an id the model made up
            }
        }
        return owned;
    }

    static Constants.BookStatus bookStatus(String value) {
        try {
            return Constants.BookStatus.valueOf(upper(value));
        } catch (Exception e) {
            throw new IllegalArgumentException("Status must be ACTIVE, DRAFT, INACTIVE or SOLD");
        }
    }
}
