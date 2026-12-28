package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.author.AuthorService;
import com.personal.rebooked.book.BookService;
import com.personal.rebooked.book.dto.BookQueryResponse;
import com.personal.rebooked.book.dto.QueryBookDTO;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.book.models.BookAuthor;
import com.personal.rebooked.category.CategoryService;
import com.personal.rebooked.category.models.Category;
import com.personal.rebooked.homepage.dto.AiPick;
import com.personal.rebooked.homepage.dto.ForYou;
import com.personal.rebooked.homepage.sections.ForYouSection;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.personal.rebooked.assistant.tools.ToolSupport.*;

/** Finding books: always offered. */
@Component
@RequiredArgsConstructor
public class DiscoverTools {
    private final BookService bookService;
    private final CategoryService categoryService;
    private final CategoryLookup categories;
    private final AuthorService authorService;
    private final ForYouSection forYouSection;

    @Tool("Search books for sale on Rebooked. All filters optional.")
    public String searchBooks(@ToolMemoryId TurnContext ctx,
                              @P(value = "words to match in title, author, category or ISBN", required = false) String query,
                              @P(value = "category name", required = false) String category,
                              @P(value = "Nigerian states, comma-separated, e.g. Lagos,Oyo", required = false) String states,
                              @P(value = "conditions, comma-separated: NEW, LIKE_NEW, GOOD, FAIR", required = false) String conditions,
                              @P(value = "minimum price in naira", required = false) Double minPrice,
                              @P(value = "maximum price in naira", required = false) Double maxPrice,
                              @P(value = "true for free books only", required = false) Boolean freeOnly,
                              @P(value = "RELEVANCE, NEWEST, PRICE_ASC or PRICE_DESC", required = false) String sort,
                              @P(value = "page number from 0", required = false) Integer page) {
        return safely(() -> {
            List<String> missing = new ArrayList<>();
            List<String> categoryIds = isBlank(category) ? List.of() : categories.ids(List.of(category), missing);
            if (!missing.isEmpty()) {
                return Map.of("error", "Unknown category: " + category, "categories", categories.names());
            }
            BookQueryResponse response = bookService.query(new QueryBookDTO(null, categoryIds,
                    isBlank(query) ? null : query.trim(), null, splitList(states),
                    splitList(conditions).stream().map(ToolSupport::upper).toList(),
                    minPrice, maxPrice, Boolean.TRUE.equals(freeOnly) ? true : null,
                    isBlank(sort) ? null : upper(sort), null, page, MAX_BOOKS));
            ctx.showBooks(response.content());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", response.totalElements());
            result.put("page", response.page());
            result.put("books", compact(response.content()));
            if (response.content().isEmpty()) result.put("hint", "Nothing matched. Suggest fewer filters or other words.");
            return result;
        });
    }

    @Tool("Full details of one book, by id or slug.")
    public String getBook(@ToolMemoryId TurnContext ctx, @P("book id or slug") String idOrSlug) {
        return safely(() -> {
            Book book = load(idOrSlug, ctx);
            ctx.showBooks(List.of(book));
            Map<String, Object> row = compact(book, true);
            if (book.getIsbn() != null) row.put("isbn", book.getIsbn());
            row.put("slug", book.getSlug());
            row.put("mine", book.getUser() != null && ctx.userId().equals(book.getUser().getId()));
            return row;
        });
    }

    @Tool("Books similar to a given book (same authors or categories).")
    public String similarBooks(@ToolMemoryId TurnContext ctx, @P("book id or slug") String idOrSlug) {
        return safely(() -> {
            Book book = load(idOrSlug, ctx);
            LinkedHashMap<String, Book> found = new LinkedHashMap<>();
            if (book.getAuthors() != null && !book.getAuthors().isEmpty()) {
                BookAuthor first = book.getAuthors().get(0);
                addAll(found, bookService.query(query(null, first.getAuthorId(), 4)).content(), book.getId());
            }
            List<String> categoryIds = book.getCategories() == null ? List.of() : book.getCategories().stream()
                    .filter(Objects::nonNull).map(Category::getId).limit(2).toList();
            if (!categoryIds.isEmpty()) {
                addAll(found, bookService.query(query(categoryIds, null, MAX_BOOKS)).content(), book.getId());
            }
            List<Book> books = found.values().stream().limit(MAX_BOOKS).toList();
            ctx.showBooks(books);
            return Map.of("similarTo", book.getTitle(), "books", compact(books));
        });
    }

    @Tool("Personal recommendations for the user, from their saved and recently viewed books.")
    public String recommendForMe(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            ForYou forYou = forYouSection.forYou(ctx.getUser());
            List<Book> books = forYou.aiPicks().stream().map(AiPick::book).toList();
            ctx.showBooks(books);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (AiPick pick : forYou.aiPicks().stream().limit(MAX_BOOKS).toList()) {
                Map<String, Object> row = compact(pick.book(), false);
                if (pick.reason() != null) row.put("reason", pick.reason());
                rows.add(row);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("personalised", forYou.personalised());
            if (forYou.basedOn() != null && !forYou.basedOn().isEmpty()) result.put("basedOn", forYou.basedOn());
            result.put("books", rows);
            return result;
        });
    }

    @Tool("All book categories with how many books are for sale in each.")
    public String listCategories(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            Map<String, Long> counts = categoryService.countActiveBooksByCategory();
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Category c : categoryService.findAll()) {
                rows.add(Map.of("name", c.getName(), "books", counts.getOrDefault(c.getId(), 0L)));
            }
            return rows;
        });
    }

    @Tool("Look up authors in the catalogue by name.")
    public String searchAuthors(@ToolMemoryId TurnContext ctx, @P("author name") String name) {
        return safely(() -> authorService.search(name, 5, ctx.userId()).stream().map(a -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", a.id());
            row.put("name", a.name());
            row.put("booksForSale", a.availableCount());
            if (a.birthYear() != null) row.put("born", a.birthYear());
            if (a.description() != null) row.put("about", a.description());
            return row;
        }).toList());
    }

    private Book load(String idOrSlug, TurnContext ctx) {
        if (isBlank(idOrSlug)) throw new IllegalArgumentException("Which book? Give its id or slug.");
        String key = idOrSlug.trim();
        return ObjectId.isValid(key) ? bookService.findVisible(key, ctx.getUser())
                : bookService.findVisibleBySlug(key, ctx.getUser());
    }

    private static QueryBookDTO query(List<String> categoryIds, String authorId, int size) {
        return new QueryBookDTO(null, categoryIds, null, authorId, null, null, null, null, null, "NEWEST", null, 0, size);
    }

    private static void addAll(Map<String, Book> into, List<Book> books, String except) {
        for (Book b : books) if (!b.getId().equals(except)) into.putIfAbsent(b.getId(), b);
    }
}
