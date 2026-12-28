package com.personal.rebooked.assistant.tools;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.rating.RatingService;
import com.personal.rebooked.rating.dto.RatingView;
import com.personal.rebooked.utils.Constants;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.personal.rebooked.assistant.tools.ToolSupport.*;
import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Purchases and seller ratings. Offered when the turn is about buying history or ratings (see ToolCatalog). */
@Component
@RequiredArgsConstructor
public class RatingTools {
    private final MongoTemplate mongoTemplate;
    private final RatingService ratingService;
    private final ActionService actions;

    @Tool("Books the user bought on Rebooked, newest first, and whether they've rated each seller.")
    public String myPurchases(@ToolMemoryId TurnContext ctx) {
        return safely(() -> {
            List<Book> bought = mongoTemplate.find(Query.query(where("buyerId").is(ctx.userId())
                            .and("status").is(Constants.BookStatus.SOLD))
                    .with(Sort.by(Sort.Direction.DESC, "soldDate")).limit(MAX_BOOKS), Book.class);
            ctx.showBooks(bought);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Book b : bought) {
                Map<String, Object> row = compact(b, false);
                row.put("rated", ratingService.hasRated(ctx.userId(), b.getId()));
                rows.add(row);
            }
            return Map.of("books", rows);
        });
    }

    @Tool("Propose rating the seller of a book the user bought, 1 to 5 stars. The user confirms on a card.")
    public String proposeRating(@ToolMemoryId TurnContext ctx, @P("book id") String bookId,
                                @P("stars from 1 to 5") Integer stars,
                                @P(value = "short comment, at most 300 characters", required = false) String comment) {
        return safely(() -> {
            if (stars == null || stars < 1 || stars > 5) return error("Stars must be 1 to 5");
            RatingView view = ratingService.get(ctx.userId(), bookId);
            if (!view.canRate()) return error("The user can only rate sellers of books they bought on Rebooked");
            String text = isBlank(comment) ? null : comment.trim();
            if (text != null && text.length() > RatingService.COMMENT_MAX) text = text.substring(0, RatingService.COMMENT_MAX);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("bookId", bookId);
            args.put("stars", stars);
            args.put("comment", text);
            String seller = view.seller() == null ? "the seller" : view.seller().userName();
            return actions.propose(ctx, ActionType.RATE_SELLER, "book:" + bookId, args,
                    "Rate " + seller + " " + stars + "★",
                    preview(view.book() == null ? "Rating" : view.book().title(),
                            view.book() == null ? null : view.book().coverUrl(),
                            "Seller", seller, "Stars", "★".repeat(stars), "Comment", text));
        });
    }
}
