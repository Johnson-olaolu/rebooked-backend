package com.personal.rebooked.assistant;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.agent.ConversationMemory;
import com.personal.rebooked.assistant.dto.*;
import com.personal.rebooked.assistant.models.AssistantMessage;
import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.assistant.provider.ProviderRouter;
import com.personal.rebooked.assistant.repositories.AssistantMessageRepository;
import com.personal.rebooked.assistant.repositories.AssistantSessionRepository;
import com.personal.rebooked.assistant.repositories.PendingActionRepository;
import com.personal.rebooked.book.BookService;
import com.personal.rebooked.book.models.Book;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.file.FileService;
import com.personal.rebooked.file.models.File;
import com.personal.rebooked.file.respositories.FileRepository;
import com.personal.rebooked.user.UserDeletedEvent;
import com.personal.rebooked.user.models.User;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Sessions, history, summaries and clean-up (§25e). Every read and write is scoped to the owner. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantSessionService {
    static final int TITLE_MAX = 60;
    static final int PAGE_MAX = 50;
    static final int HISTORY_DEFAULT = 30;
    static final int SUMMARY_SNIPPET = 400;

    private final AssistantSessionRepository sessions;
    private final AssistantMessageRepository messages;
    private final PendingActionRepository actionRepository;
    private final ActionService actions;
    private final FileRepository fileRepository;
    private final FileService fileService;
    private final BookService bookService;
    private final MongoTemplate mongoTemplate;
    private final ConversationMemory memory;
    private final ProviderRouter router;
    private final AssistantProperties properties;

    public AssistantSession create(User user) {
        AssistantSession session = new AssistantSession();
        session.setUserId(user.getId());
        session.setLastMessageAt(new Date());
        return sessions.save(session);
    }

    public SessionPage list(User user, Integer page, Integer pageSize) {
        int p = page == null || page < 0 ? 0 : page;
        int size = pageSize == null || pageSize <= 0 ? 20 : Math.min(pageSize, PAGE_MAX);
        Page<AssistantSession> result = sessions.findByUserId(user.getId(), PageRequest.of(p, size,
                Sort.by(Sort.Order.desc("pinned"), Sort.Order.desc("lastMessageAt"))));
        return new SessionPage(result.getContent().stream().map(SessionView::of).toList(), p, size,
                result.getTotalElements(), result.getTotalPages());
    }

    /** The caller's session, or 404 (also for someone else's). */
    public AssistantSession owned(User user, String id) {
        return sessions.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Chat not found"));
    }

    public AssistantSession update(User user, String id, UpdateSessionPayload payload) {
        AssistantSession session = owned(user, id);
        Update update = new Update();
        if (payload.title() != null) {
            String title = payload.title().trim();
            if (title.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", Map.of("title", "Title can't be empty"));
            }
            update.set("title", cut(title, TITLE_MAX));
        }
        if (payload.pinned() != null) update.set("pinned", payload.pinned());
        if (!update.getUpdateObject().isEmpty()) {
            mongoTemplate.updateFirst(Query.query(where("_id").is(session.getId())), update, AssistantSession.class);
        }
        return owned(user, id);
    }

    /** Sets the title from the first message, if the session has none yet. True when it was set. */
    public boolean titleFromFirstMessage(AssistantSession session, String text, boolean hasImages) {
        if (session.getTitle() != null) return false;
        String title = text == null || text.isBlank() ? (hasImages ? "Photo" : "New chat")
                : cut(text.trim().replaceAll("\\s+", " "), TITLE_MAX);
        var result = mongoTemplate.updateFirst(Query.query(where("_id").is(session.getId()).and("title").is(null)),
                new Update().set("title", title), AssistantSession.class);
        if (result.getModifiedCount() > 0) {
            session.setTitle(title);
            return true;
        }
        return false;
    }

    public void delete(User user, String id) {
        deleteSession(owned(user, id));
    }

    void deleteSession(AssistantSession session) {
        Set<String> fileIds = new HashSet<>();
        Query withFiles = Query.query(where("sessionId").is(session.getId()).and("fileIds.0").exists(true));
        withFiles.fields().include("fileIds");
        for (AssistantMessage m : mongoTemplate.find(withFiles, AssistantMessage.class)) fileIds.addAll(m.getFileIds());
        messages.deleteBySessionId(session.getId());
        actionRepository.deleteBySessionId(session.getId());
        sessions.deleteById(session.getId());
        deletePhotos(fileIds, session.getUserId());
    }

    /** Chat-only photos; one that became a listing's cover is kept by deleteIfUnused. */
    private void deletePhotos(Collection<String> fileIds, String ownerId) {
        if (fileIds.isEmpty()) return;
        for (File file : fileRepository.findAllById(fileIds)) {
            if (FileService.ASSISTANT_PURPOSE.equals(file.getPurpose())) fileService.deleteIfUnused(file, ownerId);
        }
    }

    /** Oldest first; before is a message id from a previous page. TOOL rows are model-only and never listed. */
    public MessagePage history(User user, String sessionId, String before, Integer limit) {
        AssistantSession session = owned(user, sessionId);
        int size = limit == null || limit <= 0 ? HISTORY_DEFAULT : Math.min(limit, PAGE_MAX);
        PageRequest page = PageRequest.of(0, size);
        List<AssistantMessage> rows;
        if (before != null && !before.isBlank()) {
            AssistantMessage cursor = messages.findById(before)
                    .filter(m -> m.getSessionId().equals(session.getId()))
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Validation failed",
                            Map.of("before", "Unknown message")));
            rows = messages.findBySessionIdAndRoleNotAndSeqLessThanOrderBySeqDesc(session.getId(),
                    AssistantMessage.Role.TOOL, cursor.getSeq(), page);
        } else {
            rows = messages.findBySessionIdAndRoleNotOrderBySeqDesc(session.getId(), AssistantMessage.Role.TOOL, page);
        }
        String nextBefore = rows.size() == size ? rows.get(rows.size() - 1).getId() : null;
        List<AssistantMessage> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        return new MessagePage(views(ordered), nextBefore);
    }

    private List<MessageView> views(List<AssistantMessage> rows) {
        Set<String> fileIds = new LinkedHashSet<>();
        Set<String> bookIds = new LinkedHashSet<>();
        Set<String> actionIds = new LinkedHashSet<>();
        for (AssistantMessage m : rows) {
            fileIds.addAll(m.getFileIds());
            bookIds.addAll(m.getBookIds());
            actionIds.addAll(m.getActionIds());
        }
        Map<String, File> files = new HashMap<>();
        if (!fileIds.isEmpty()) fileRepository.findAllById(fileIds).forEach(f -> files.put(f.getId(), f));
        Map<String, Book> books = bookService.booksInOrder(new ArrayList<>(bookIds)).stream()
                .collect(Collectors.toMap(Book::getId, b -> b, (a, b) -> a));
        Map<String, ActionView> actionViews = actions.views(actionIds).stream()
                .collect(Collectors.toMap(ActionView::id, a -> a));
        return rows.stream().map(m -> new MessageView(m.getId(), m.getRole(), m.getText(),
                m.getFileIds().stream().map(files::get).filter(Objects::nonNull).toList(),
                m.getBookIds().stream().map(books::get).filter(Objects::nonNull).toList(),
                m.getActionIds().stream().map(actionViews::get).filter(Objects::nonNull).toList(),
                m.getCreatedAt())).toList();
    }

    /**
     * Once enough messages have scrolled out of the model's window, fold them into the session summary so older
     * context isn't lost (§25h). Best effort: a failure just leaves the old summary.
     */
    public void maybeSummarize(String sessionId) {
        AssistantSession session = sessions.findById(sessionId).orElse(null);
        if (session == null) return;
        long cutoff = (long) session.getMessageCount() - properties.getWindowMessages();
        if (cutoff - session.getSummarizedCount() < properties.getSummaryAfter()) return;
        List<AssistantMessage> rows = memory.between(sessionId, session.getSummarizedCount(), cutoff);
        if (rows.isEmpty()) return;
        StringBuilder transcript = new StringBuilder();
        for (AssistantMessage m : rows) {
            if (m.getText() == null || m.getText().isBlank()) continue;
            transcript.append(m.getRole() == AssistantMessage.Role.USER ? "User: " : "Assistant: ")
                    .append(cut(m.getText().replaceAll("\\s+", " "), SUMMARY_SNIPPET)).append('\n');
        }
        String prompt = "Summarise this conversation between a user and the Rebooked book marketplace assistant in at "
                + "most 80 words. Keep what matters later: books discussed (titles, prices), the user's tastes, "
                + "decisions and open requests. Plain text only.\n"
                + (session.getSummary() == null ? "" : "Earlier summary: " + session.getSummary() + "\n")
                + "Conversation:\n" + transcript;
        for (ProviderRouter.Handle handle : router.available()) {
            try {
                router.recordRequest(handle);
                ChatResponse response = handle.chat().chat(ChatRequest.builder().messages(UserMessage.from(prompt)).build());
                router.recordUsage(handle, response.tokenUsage());
                String summary = response.aiMessage().text();
                if (summary == null || summary.isBlank()) return;
                mongoTemplate.updateFirst(Query.query(where("_id").is(sessionId)),
                        new Update().set("summary", cut(summary.trim(), 1200)).set("summarizedCount", (int) cutoff),
                        AssistantSession.class);
                return;
            } catch (Exception e) {
                router.recordFailure(handle, e);
            }
        }
    }

    /** Sessions silent for longer than assistant.session-retention. Returns how many were deleted. */
    public int deleteStale() {
        Date cutoff = new Date(System.currentTimeMillis() - properties.getSessionRetention().toMillis());
        int deleted = 0;
        List<AssistantSession> batch;
        do {
            batch = sessions.findTop200ByLastMessageAtBefore(cutoff);
            for (AssistantSession s : batch) {
                deleteSession(s);
                deleted++;
            }
        } while (batch.size() == 200);
        return deleted;
    }

    /** Chat photos older than assistant.upload-retention that no listing or profile uses. */
    public int deleteOldPhotos() {
        Date cutoff = new Date(System.currentTimeMillis() - properties.getUploadRetention().toMillis());
        List<File> old = mongoTemplate.find(Query.query(where("purpose").is(FileService.ASSISTANT_PURPOSE)
                .and("createdAt").lt(cutoff)).limit(500), File.class);
        int checked = 0;
        for (File file : old) {
            if (file.getUser() == null) continue;
            fileService.deleteIfUnused(file, file.getUser().getId());
            checked++;
        }
        return checked;
    }

    /** Runs in the deleting request: a few deletes per session, and the account is gone either way. */
    @EventListener
    public void onUserDeleted(UserDeletedEvent event) {
        for (AssistantSession s : sessions.findByUserId(event.userId())) deleteSession(s);
        messages.deleteByUserId(event.userId());
        actionRepository.deleteByUserId(event.userId());
        log.info("Assistant data removed for a deleted account");
    }

    static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1).trim() + "…";
    }
}
