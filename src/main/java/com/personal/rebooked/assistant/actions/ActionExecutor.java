package com.personal.rebooked.assistant.actions;

import com.personal.rebooked.assistant.models.PendingAction;
import com.personal.rebooked.assistant.tools.CategoryLookup;
import com.personal.rebooked.author.AuthorNames;
import com.personal.rebooked.author.AuthorService;
import com.personal.rebooked.author.dto.AuthorSummary;
import com.personal.rebooked.author.dto.ProposalPayload;
import com.personal.rebooked.book.BookService;
import com.personal.rebooked.book.dto.CreateBookDto;
import com.personal.rebooked.book.dto.UpdateBookDTO;
import com.personal.rebooked.book.dto.UpdateBookStatusDTO;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.book.saved.SavedBookService;
import com.personal.rebooked.conversation.ConversationService;
import com.personal.rebooked.conversation.dto.ConversationView;
import com.personal.rebooked.conversation.dto.StartConversationPayload;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.notification.NotificationChannel;
import com.personal.rebooked.notification.NotificationType;
import com.personal.rebooked.notification.PreferenceService;
import com.personal.rebooked.rating.RatingService;
import com.personal.rebooked.rating.dto.RatePayload;
import com.personal.rebooked.user.UserService;
import com.personal.rebooked.user.dto.AddressDTO;
import com.personal.rebooked.user.dto.UpdateProfileDTO;
import com.personal.rebooked.user.models.User;
import com.personal.rebooked.utils.Constants;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Runs a confirmed action through the same service the REST/STOMP API uses, as the confirming user, so every
 * existing validation and ownership check applies (§25d). Throws the services' own exceptions on failure.
 */
@Component
@RequiredArgsConstructor
public class ActionExecutor {
    private final BookService bookService;
    private final SavedBookService savedBookService;
    private final ConversationService conversationService;
    private final AuthorService authorService;
    private final CategoryLookup categories;
    private final UserService userService;
    private final PreferenceService preferenceService;
    private final RatingService ratingService;

    public Map<String, Object> execute(PendingAction action, User user) {
        Args a = new Args(action.getArgs());
        String me = user.getId();
        return switch (action.getType()) {
            case SAVE_BOOK -> {
                savedBookService.save(me, a.required("bookId"));
                yield result("Saved to your list", "bookId", a.str("bookId"));
            }
            case UNSAVE_BOOK -> {
                savedBookService.unsave(me, a.required("bookId"));
                yield result("Removed from your saved books", "bookId", a.str("bookId"));
            }
            case MESSAGE_SELLER -> {
                // The action id is the clientId, so a retried confirm can't send the message twice
                ConversationView view = conversationService.start(me,
                        new StartConversationPayload(action.getId(), a.required("bookId"), a.required("message")));
                yield result("Message sent to the seller", "conversationId", view.id());
            }
            case CREATE_LISTING -> createListing(user, a);
            case UPDATE_LISTING -> {
                List<String> categoryIds = a.list("categories").isEmpty() ? null : categoryIds(a.list("categories"));
                Book book = bookService.update(user, a.required("bookId"), new UpdateBookDTO(
                        a.str("title"), null, a.dbl("price"), a.bool("isFree"), condition(a.str("condition")),
                        a.str("isbn"), a.str("description"), null, null, categoryIds, null));
                yield result("Listing updated", "bookId", book.getId(), "slug", book.getSlug());
            }
            case CHANGE_LISTING_STATUS -> {
                Constants.BookStatus status = Constants.BookStatus.valueOf(a.required("status"));
                Book book = bookService.updateStatus(user, a.required("bookId"),
                        new UpdateBookStatusDTO(status, a.str("buyerId")));
                yield result(switch (status) {
                    case SOLD -> "Marked as sold";
                    case ACTIVE -> "Listing is live";
                    case INACTIVE -> "Listing hidden";
                    case DRAFT -> "Moved to drafts";
                }, "bookId", book.getId());
            }
            case DELETE_LISTING -> {
                bookService.delete(user, a.required("bookId"));
                yield result("Listing deleted", "bookId", a.str("bookId"));
            }
            case UPDATE_PROFILE -> {
                AddressDTO address = a.str("state") == null && a.str("city") == null ? null
                        : new AddressDTO(null, a.str("state"), a.str("city"), null, null, null, null, null);
                userService.updateUserProfile(me, new UpdateProfileDTO(a.str("userName"), a.str("bio"),
                        a.str("contactEmail"), a.str("contactPhone"), null, address));
                yield result("Profile updated");
            }
            case NOTIFICATION_PREFERENCE -> {
                preferenceService.update(me, NotificationType.valueOf(a.required("type")),
                        NotificationChannel.valueOf(a.required("channel")), a.bool("enabled"));
                yield result(Boolean.TRUE.equals(a.bool("enabled")) ? "Notifications turned on" : "Notifications turned off");
            }
            case RATE_SELLER -> {
                ratingService.rate(me, a.required("bookId"), new RatePayload(a.integer("stars"), a.str("comment")));
                yield result("Thanks, your rating was saved", "bookId", a.str("bookId"));
            }
        };
    }

    private Map<String, Object> createListing(User user, Args a) {
        List<String> images = a.list("imageFileIds");
        boolean publish = Boolean.TRUE.equals(a.bool("publish"));
        CreateBookDto dto = new CreateBookDto(
                a.required("title"),
                authorIds(a.list("authors"), user.getId()),
                a.dbl("price"),
                a.bool("isFree"),
                condition(a.str("condition")),
                a.str("isbn"),
                a.str("description"),
                images.isEmpty() ? null : images.get(0),
                images.size() > 1 ? images.subList(1, images.size()) : null,
                categoryIds(a.list("categories")),
                null,
                publish ? "ACTIVE" : "DRAFT");
        Book book = bookService.create(user, dto);
        return result(publish ? "Your listing is live" : "Saved as a draft", "bookId", book.getId(),
                "slug", book.getSlug(), "status", book.getStatus().name());
    }

    /**
     * An exact catalogue match by name or alias; otherwise the existing proposal flow, which returns either the new
     * author or its closest existing matches (the first one is used).
     */
    List<String> authorIds(List<String> names, String userId) {
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            String folded = AuthorNames.fold(name);
            if (folded == null || folded.length() < 2) continue;
            Optional<AuthorSummary> exact = authorService.search(name, 5, userId).stream()
                    .filter(h -> folded.equals(AuthorNames.fold(h.name()))
                            || (h.matchedAlias() != null && folded.equals(AuthorNames.fold(h.matchedAlias()))))
                    .findFirst();
            String id = exact.map(AuthorSummary::id).orElseGet(() -> {
                var outcome = authorService.propose(userId, new ProposalPayload(name, false));
                if (outcome.result().author() != null) return outcome.result().author().id();
                List<AuthorSummary> candidates = outcome.result().candidates();
                return candidates.isEmpty() ? null : candidates.get(0).id();
            });
            if (id != null && !ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    private List<String> categoryIds(List<String> names) {
        return categories.ids(names, null);
    }

    static Constants.BookCondition condition(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Constants.BookCondition.valueOf(value.trim().toUpperCase(Locale.ROOT).replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Condition must be NEW, LIKE_NEW, GOOD or FAIR");
        }
    }

    private static Map<String, Object> result(String message, Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", message);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    /** Typed reads from the stored args (Mongo may hand numbers back as Integer, Long or Double). */
    record Args(Map<String, Object> values) {
        String str(String key) {
            Object v = values.get(key);
            return v == null ? null : v.toString();
        }

        String required(String key) {
            String v = str(key);
            if (v == null || v.isBlank()) throw new ApiException(HttpStatus.BAD_REQUEST, key + " is missing");
            return v;
        }

        Double dbl(String key) {
            return values.get(key) instanceof Number n ? n.doubleValue() : null;
        }

        Integer integer(String key) {
            return values.get(key) instanceof Number n ? n.intValue() : null;
        }

        Boolean bool(String key) {
            return values.get(key) instanceof Boolean b ? b : null;
        }

        List<String> list(String key) {
            if (!(values.get(key) instanceof Collection<?> c)) return List.of();
            return c.stream().filter(Objects::nonNull).map(Object::toString).toList();
        }
    }
}
