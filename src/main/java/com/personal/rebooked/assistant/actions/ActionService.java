package com.personal.rebooked.assistant.actions;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.agent.ConversationMemory;
import com.personal.rebooked.assistant.agent.TurnContext;
import com.personal.rebooked.assistant.dto.ActionView;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.assistant.models.PendingAction;
import com.personal.rebooked.assistant.repositories.AssistantSessionRepository;
import com.personal.rebooked.assistant.repositories.PendingActionRepository;
import com.personal.rebooked.assistant.tools.ToolSupport;
import com.personal.rebooked.conversation.ChatException;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.user.models.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Propose → confirm (§25d). The model can only propose; the change runs when the owner confirms, at most once.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ActionService {
    private final MongoTemplate mongoTemplate;
    private final PendingActionRepository actions;
    private final AssistantSessionRepository sessions;
    private final ActionExecutor executor;
    private final ConversationMemory memory;
    private final AssistantProperties properties;

    /** Called by propose* tools: saves the proposal, shows the confirm card, and tells the model to wait. */
    public String propose(TurnContext ctx, ActionType type, String targetKey, Map<String, Object> args,
                          String summary, Map<String, Object> preview) {
        if (targetKey != null) {
            mongoTemplate.updateMulti(
                    Query.query(where("sessionId").is(ctx.getSession().getId()).and("type").is(type)
                            .and("targetKey").is(targetKey).and("status").is(PendingAction.Status.PENDING)),
                    new Update().set("status", PendingAction.Status.SUPERSEDED).set("decidedAt", new Date()),
                    PendingAction.class);
        }
        PendingAction action = new PendingAction();
        action.setSessionId(ctx.getSession().getId());
        action.setUserId(ctx.userId());
        action.setType(type);
        action.setTargetKey(targetKey);
        args.values().removeIf(Objects::isNull);
        action.setArgs(args);
        action.setSummary(summary);
        action.setPreview(preview);
        action.setExpiresAt(new Date(System.currentTimeMillis() + properties.getActionTtl().toMillis()));
        action = actions.save(action);

        ctx.addAction(action.getId());
        ctx.emit("action", ActionView.of(action));
        return ToolSupport.json(Map.of(
                "status", "awaiting_confirmation",
                "actionId", action.getId(),
                "summary", summary,
                "next", "Nothing has changed yet. Tell the user to check the card and tap Confirm."));
    }

    public ActionView confirm(User user, String id) {
        PendingAction claimed = mongoTemplate.findAndModify(
                Query.query(where("_id").is(id).and("userId").is(user.getId())
                        .and("status").is(PendingAction.Status.PENDING).and("expiresAt").gt(new Date())),
                new Update().set("status", PendingAction.Status.EXECUTING).set("decidedAt", new Date()),
                FindAndModifyOptions.options().returnNew(true),
                PendingAction.class);
        if (claimed == null) throw notActionable(user, id);

        Map<String, Object> result;
        PendingAction.Status status;
        try {
            result = executor.execute(claimed, user);
            status = PendingAction.Status.EXECUTED;
        } catch (ApiException e) {
            result = failure(e.getMessage(), e.getErrors());
            status = PendingAction.Status.FAILED;
        } catch (ChatException e) {
            result = failure(e.getMessage(), e.getErrors());
            status = PendingAction.Status.FAILED;
        } catch (ResponseStatusException e) {
            result = failure(e.getReason(), null);
            status = PendingAction.Status.FAILED;
        } catch (RuntimeException e) {
            log.error("Assistant action {} ({}) failed", id, claimed.getType(), e);
            result = failure("Something went wrong. Nothing was changed.", null);
            status = PendingAction.Status.FAILED;
        }
        claimed.setStatus(status);
        claimed.setResult(result);
        actions.save(claimed);

        String outcome = status == PendingAction.Status.EXECUTED
                ? "The user confirmed: " + claimed.getSummary() + ". Done: " + result.get("message")
                : "The user confirmed: " + claimed.getSummary() + ", but it failed: " + result.get("message")
                  + (result.get("errors") instanceof Map<?, ?> m && !m.isEmpty() ? " " + m : "");
        sessionOf(claimed).ifPresent(s -> memory.note(s, outcome, claimed.getId()));
        return ActionView.of(claimed);
    }

    public ActionView cancel(User user, String id) {
        PendingAction cancelled = mongoTemplate.findAndModify(
                Query.query(where("_id").is(id).and("userId").is(user.getId())
                        .and("status").is(PendingAction.Status.PENDING)),
                new Update().set("status", PendingAction.Status.CANCELLED).set("decidedAt", new Date()),
                FindAndModifyOptions.options().returnNew(true),
                PendingAction.class);
        if (cancelled == null) throw notActionable(user, id);
        sessionOf(cancelled).ifPresent(s ->
                memory.note(s, "The user cancelled: " + cancelled.getSummary(), cancelled.getId()));
        return ActionView.of(cancelled);
    }

    public List<ActionView> views(Collection<String> ids) {
        if (ids.isEmpty()) return List.of();
        return actions.findByIdIn(ids).stream().map(ActionView::of).toList();
    }

    /** 404 for someone else's or a missing action; 409 when it's already decided or expired. */
    private ApiException notActionable(User user, String id) {
        Optional<PendingAction> existing = actions.findByIdAndUserId(id, user.getId());
        if (existing.isEmpty()) return new ApiException(HttpStatus.NOT_FOUND, "Action not found");
        PendingAction.Status status = existing.get().effectiveStatus();
        String message = switch (status) {
            case EXPIRED -> "This suggestion has expired. Ask the assistant again.";
            case SUPERSEDED -> "A newer suggestion replaced this one.";
            case EXECUTED, EXECUTING -> "This was already confirmed.";
            case CANCELLED -> "This was cancelled.";
            default -> "This can't be changed any more.";
        };
        return new ApiException(HttpStatus.CONFLICT, message);
    }

    private Optional<AssistantSession> sessionOf(PendingAction action) {
        return sessions.findById(action.getSessionId());
    }

    private static Map<String, Object> failure(String message, Map<String, String> errors) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", message == null ? "That didn't work" : message);
        if (errors != null && !errors.isEmpty()) result.put("errors", errors);
        return result;
    }
}
