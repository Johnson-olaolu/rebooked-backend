package com.personal.rebooked.assistant;

import com.personal.rebooked.assistant.agent.*;
import com.personal.rebooked.assistant.dto.SendMessagePayload;
import com.personal.rebooked.assistant.dto.SessionView;
import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.assistant.provider.ProviderRouter;
import com.personal.rebooked.assistant.vision.VisionExtractor;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.file.FileService;
import com.personal.rebooked.file.models.File;
import com.personal.rebooked.file.respositories.FileRepository;
import com.personal.rebooked.user.models.User;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * POST /assistant/sessions/{id}/messages (§25g): checks limits up front (plain JSON errors), then streams the turn
 * as server-sent events from the assistant executor: session?, tool*, books*, action*, token*, then done or error.
 */
@Slf4j
@Service
public class AssistantTurnService {
    static final ZoneId ZONE = ZoneId.of("Africa/Lagos");

    private final AssistantSessionService sessions;
    private final ConversationMemory memory;
    private final AgentLoop loop;
    private final ToolCatalog tools;
    private final SystemPrompt systemPrompt;
    private final VisionExtractor vision;
    private final ProviderRouter router;
    private final FileRepository fileRepository;
    private final AssistantRedis redis;
    private final AssistantProperties properties;
    private final ThreadPoolTaskExecutor executor;

    public AssistantTurnService(AssistantSessionService sessions, ConversationMemory memory, AgentLoop loop,
                                ToolCatalog tools, SystemPrompt systemPrompt, VisionExtractor vision,
                                ProviderRouter router, FileRepository fileRepository, AssistantRedis redis,
                                AssistantProperties properties,
                                @Qualifier("assistantExecutor") ThreadPoolTaskExecutor executor) {
        this.sessions = sessions;
        this.memory = memory;
        this.loop = loop;
        this.tools = tools;
        this.systemPrompt = systemPrompt;
        this.vision = vision;
        this.router = router;
        this.fileRepository = fileRepository;
        this.redis = redis;
        this.properties = properties;
        this.executor = executor;
    }

    public SseEmitter send(User user, String sessionId, SendMessagePayload payload) {
        AssistantSession session = sessions.owned(user, sessionId);
        String text = payload == null || payload.text() == null ? "" : payload.text().trim();
        List<File> files = files(user, payload == null ? null : payload.fileIds());
        if (text.isEmpty() && files.isEmpty()) throw invalid("text", "Type a message");
        if (text.length() > properties.getMaxMessageLength()) {
            throw invalid("text", "Messages can be at most " + properties.getMaxMessageLength() + " characters");
        }
        if (!router.anyConfigured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is offline right now.");
        }
        checkLimits(user);
        String lock = "assistant:inflight:" + session.getId();
        if (!redis.claim(lock, properties.getStreamTimeout().plusSeconds(30))) {
            throw new ApiException(HttpStatus.CONFLICT, "Still answering your last message");
        }

        SseEmitter emitter = new SseEmitter(properties.getStreamTimeout().toMillis());
        TurnContext ctx = new TurnContext(user, session, new EmitterSink(emitter));
        emitter.onCompletion(ctx::cancel);
        emitter.onTimeout(ctx::cancel);
        emitter.onError(e -> ctx.cancel());
        try {
            executor.execute(() -> run(ctx, emitter, text, files, lock));
        } catch (TaskRejectedException e) {
            redis.delete(lock);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is busy right now. Please try again in a minute.");
        }
        return emitter;
    }

    private void run(TurnContext ctx, SseEmitter emitter, String text, List<File> files, String lock) {
        long started = System.currentTimeMillis();
        AssistantSession session = ctx.getSession();
        try {
            if (sessions.titleFromFirstMessage(session, text, !files.isEmpty())) {
                ctx.emit("session", SessionView.of(session));
            }
            String photos = "";
            if (!files.isEmpty()) {
                ctx.emit("tool", Map.of("name", "readPhotos", "label", "Reading your photo", "status", "running"));
                photos = vision.describe(files);
                ctx.emit("tool", Map.of("name", "readPhotos", "label", "Reading your photo", "status", "done"));
            }
            String forModel = photos.isEmpty() ? text : (text.isEmpty() ? photos : text + "\n\n" + photos);
            AssistantMessage userRow = memory.append(session, AssistantMessage.Role.USER, text,
                    UserMessage.from(forModel), files.stream().map(File::getId).toList(), null, null);
            ctx.emit("message", Map.of("id", userRow.getId(), "role", "USER"));

            List<ChatMessage> history = memory.window(session.getId());
            Set<ToolCatalog.Group> groups = tools.groupsFor(text, !files.isEmpty(), history);
            AgentLoop.Outcome outcome = loop.run(ctx, systemPrompt.render(ctx.getUser(), session.getSummary()),
                    history, groups);

            Map<String, Object> done = new LinkedHashMap<>();
            done.put("messageId", outcome.reply().getId());
            done.put("bookIds", outcome.reply().getBookIds());
            done.put("actionIds", outcome.reply().getActionIds());
            ctx.emit("done", done);
            log.info("Assistant turn: provider={} rounds={} groups={} tokens={} ms={}", outcome.lastProvider(),
                    outcome.rounds(), groups, outcome.usage() == null ? null : outcome.usage().totalTokenCount(),
                    System.currentTimeMillis() - started);
        } catch (AgentLoop.AssistantUnavailableException e) {
            log.warn("Assistant turn not answered: {}", e.getCause() == null ? e.getMessage() : e.getCause().toString());
            ctx.emit("error", Map.of("message", e.getMessage()));
        } catch (Exception e) {
            log.error("Assistant turn failed", e);
            ctx.emit("error", Map.of("message", "Something went wrong. Please try again."));
        } finally {
            redis.delete(lock);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // the client already left
            }
        }
        try {
            sessions.maybeSummarize(session.getId());
        } catch (Exception e) {
            log.warn("Assistant summary failed: {}", e.toString());
        }
    }

    /** Owned uploads only, at most assistant.max-images. */
    private List<File> files(User user, List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<String> unique = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (unique.size() > properties.getMaxImages()) {
            throw invalid("fileIds", "Send at most " + properties.getMaxImages() + " photos at a time");
        }
        List<File> files = new ArrayList<>();
        Map<String, File> found = new HashMap<>();
        fileRepository.findAllById(unique).forEach(f -> found.put(f.getId(), f));
        for (String id : unique) {
            File f = found.get(id);
            if (f == null || !FileService.isOwnedBy(f, user.getId())) throw invalid("fileIds", "Photo not found");
            files.add(f);
        }
        return files;
    }

    /** Per user: a short burst limit and a daily allowance, because the free-tier quota is shared (§25h). */
    void checkLimits(User user) {
        long minute = redis.add("assistant:rate:m:" + user.getId() + ":" + (System.currentTimeMillis() / 60_000), 1,
                Duration.ofMinutes(1));
        if (minute > properties.getUserMessagesPerMinute()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "You're sending messages quickly. Wait a moment and try again.");
        }
        String day = LocalDate.now(ZONE).format(DateTimeFormatter.BASIC_ISO_DATE);
        long today = redis.add("assistant:rate:d:" + user.getId() + ":" + day, 1, Duration.ofDays(2));
        if (today > properties.getUserDailyMessages()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Daily assistant limit reached. Search and listing still work as usual.");
        }
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", Map.of(field, message));
    }

    /** SseEmitter isn't thread-safe; tokens arrive on the HTTP client's thread, the rest on the turn's. */
    static final class EmitterSink implements EventSink {
        private final SseEmitter emitter;
        private volatile boolean closed = false;

        EmitterSink(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @Override
        public synchronized void send(String event, Object data) {
            if (closed) return;
            try {
                emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
            } catch (Exception e) {
                closed = true; // the client went away; the turn finishes and is saved anyway
            }
        }
    }
}
