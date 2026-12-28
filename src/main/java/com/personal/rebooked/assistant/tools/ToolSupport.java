package com.personal.rebooked.assistant.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.book.models.BookAuthor;
import com.personal.rebooked.category.models.Category;
import com.personal.rebooked.conversation.ChatException;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.user.dto.PublicUserDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.function.Supplier;

/**
 * Tool results for the model: compact JSON to keep free-tier token use low (§25h), and service errors turned into
 * {"error": …} so the model can explain them instead of the turn failing.
 */
@Slf4j
public final class ToolSupport {
    public static final int DESCRIPTION_MAX = 160;
    public static final int MAX_BOOKS = 8;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    private ToolSupport() {}

    public static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return "{\"error\":\"Could not format the result\"}";
        }
    }

    public static String error(String message) {
        return json(Map.of("error", message));
    }

    /** Runs a tool body; a service error becomes {"error": message, "fields": {...}}. */
    public static String safely(Supplier<Object> body) {
        try {
            Object result = body.get();
            return result instanceof String s ? s : json(result);
        } catch (ApiException e) {
            return errorWithFields(e.getMessage(), e.getErrors());
        } catch (ChatException e) {
            return errorWithFields(e.getMessage(), e.getErrors());
        } catch (ResponseStatusException e) {
            return error(e.getReason() == null ? "Not found" : e.getReason());
        } catch (IllegalArgumentException e) {
            return error(e.getMessage());
        } catch (Exception e) {
            log.warn("Assistant tool failed", e);
            return error("Something went wrong on Rebooked's side");
        }
    }

    private static String errorWithFields(String message, Map<String, String> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        if (fields != null && !fields.isEmpty()) body.put("fields", fields);
        return json(body);
    }

    /** The fields the model needs to talk about a book. */
    public static Map<String, Object> compact(Book b, boolean fullDescription) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", b.getId());
        row.put("title", b.getTitle());
        List<String> authors = b.getAuthors() == null ? List.of()
                : b.getAuthors().stream().map(BookAuthor::getName).filter(Objects::nonNull).toList();
        if (!authors.isEmpty()) row.put("authors", authors);
        if (b.isFree()) row.put("price", "free");
        else if (b.getPrice() != null) row.put("price", b.getPrice());
        if (b.getCondition() != null) row.put("condition", b.getCondition().name());
        if (b.getStatus() != null) row.put("status", b.getStatus().name());
        if (b.getLocation() != null) {
            String place = joinNonBlank(b.getLocation().getCity(), b.getLocation().getState());
            if (!place.isEmpty()) row.put("location", place);
        }
        if (b.getCategories() != null) {
            List<String> categories = b.getCategories().stream().filter(Objects::nonNull).map(Category::getName)
                    .filter(Objects::nonNull).toList();
            if (!categories.isEmpty()) row.put("categories", categories);
        }
        PublicUserDTO seller = b.getSeller();
        if (seller != null) {
            row.put("seller", seller.userName());
            if (seller.rating() != null && seller.rating().count() > 0) {
                row.put("sellerRating", Math.round(seller.rating().average() * 10) / 10.0);
            }
        }
        String description = b.getDescription() == null ? "" : b.getDescription().trim();
        int max = fullDescription ? 600 : DESCRIPTION_MAX;
        if (!description.isEmpty()) {
            row.put("description", description.length() > max ? description.substring(0, max) + "…" : description);
        }
        return row;
    }

    public static List<Map<String, Object>> compact(List<Book> books) {
        return books.stream().limit(MAX_BOOKS).map(b -> compact(b, false)).toList();
    }

    /** A confirm card: { title, imageUrl?, rows: [{label, value}] }; null values are skipped. */
    public static Map<String, Object> preview(String title, String imageUrl, Object... labelValuePairs) {
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("title", title);
        if (imageUrl != null) preview.put("imageUrl", imageUrl);
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 0; i + 1 < labelValuePairs.length; i += 2) {
            Object value = labelValuePairs[i + 1];
            if (value == null || (value instanceof String s && s.isBlank())) continue;
            rows.add(Map.of("label", labelValuePairs[i].toString(), "value", value.toString()));
        }
        preview.put("rows", rows);
        return preview;
    }

    public static String coverUrl(Book b) {
        if (b.getCoverImage() != null && b.getCoverImage().getUrl() != null) return b.getCoverImage().getUrl();
        if (b.getImages() != null && !b.getImages().isEmpty() && b.getImages().get(0) != null) {
            return b.getImages().get(0).getUrl();
        }
        return null;
    }

    public static String naira(Double amount) {
        if (amount == null) return null;
        return "₦" + String.format(Locale.ROOT, "%,.0f", amount);
    }

    public static String price(Book b) {
        return b.isFree() ? "Free" : naira(b.getPrice());
    }

    public static String joinNonBlank(String... parts) {
        return String.join(", ", Arrays.stream(parts).filter(p -> p != null && !p.isBlank()).toList());
    }

    public static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** "a, b ,c" or a list the model sent as one string → trimmed non-blank values. */
    public static List<String> splitList(String value) {
        if (isBlank(value)) return List.of();
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public static String upper(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }
}
