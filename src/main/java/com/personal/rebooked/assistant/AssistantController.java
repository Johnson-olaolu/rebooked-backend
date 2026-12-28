package com.personal.rebooked.assistant;

import com.personal.rebooked.assistant.actions.ActionService;
import com.personal.rebooked.assistant.dto.SendMessagePayload;
import com.personal.rebooked.assistant.dto.SessionView;
import com.personal.rebooked.assistant.dto.UpdateSessionPayload;
import com.personal.rebooked.file.FileService;
import com.personal.rebooked.file.models.File;
import com.personal.rebooked.security.CurrentUser;
import com.personal.rebooked.user.models.User;
import com.personal.rebooked.utils.ResponseHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/** The Rebooked assistant (API_CHANGES.md §25). Logged-in users only. */
@Tag(name = "Assistant")
@RestController
@RequestMapping("/assistant")
@RequiredArgsConstructor
public class AssistantController {
    private final AssistantSessionService sessions;
    private final AssistantTurnService turns;
    private final ActionService actions;
    private final FileService fileService;

    @PostMapping("/sessions")
    public ResponseEntity<Object> create() {
        return ResponseHandler.generateResponse(SessionView.of(sessions.create(CurrentUser.require())),
                "Chat created", HttpStatus.CREATED);
    }

    @GetMapping("/sessions")
    public ResponseEntity<Object> list(@RequestParam(required = false) Integer page,
                                       @RequestParam(required = false) Integer pageSize) {
        return ResponseHandler.generateResponse(sessions.list(CurrentUser.require(), page, pageSize), "Chats fetched");
    }

    @GetMapping("/sessions/{id}")
    public ResponseEntity<Object> get(@PathVariable String id) {
        return ResponseHandler.generateResponse(SessionView.of(sessions.owned(CurrentUser.require(), id)), "Chat fetched");
    }

    @PatchMapping("/sessions/{id}")
    public ResponseEntity<Object> update(@PathVariable String id, @RequestBody UpdateSessionPayload payload) {
        return ResponseHandler.generateResponse(SessionView.of(sessions.update(CurrentUser.require(), id, payload)),
                "Chat updated");
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Object> delete(@PathVariable String id) {
        sessions.delete(CurrentUser.require(), id);
        return ResponseHandler.generateResponse(null, "Chat deleted");
    }

    @GetMapping("/sessions/{id}/messages")
    public ResponseEntity<Object> history(@PathVariable String id, @RequestParam(required = false) String before,
                                          @RequestParam(required = false) Integer limit) {
        return ResponseHandler.generateResponse(sessions.history(CurrentUser.require(), id, before, limit),
                "Messages fetched");
    }

    @Operation(summary = "Send a message; the reply streams back as server-sent events",
            description = "Events: session, message, tool, books, action, token, then done or error. "
                    + "Limit and validation errors come back as JSON before the stream starts.")
    @PostMapping(value = "/sessions/{id}/messages", produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter send(@PathVariable String id, @RequestBody SendMessagePayload payload) {
        return turns.send(CurrentUser.require(), id, payload);
    }

    @PostMapping(value = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Object> upload(@RequestParam(value = "file", required = false) MultipartFile file) {
        User user = CurrentUser.require();
        FileService.validateImage(file);
        File saved = fileService.uploadForAssistant(file, user);
        return ResponseHandler.generateResponse(Map.of("fileId", saved.getId(), "url", saved.getUrl()),
                "Photo uploaded", HttpStatus.CREATED);
    }

    @PostMapping("/actions/{id}/confirm")
    public ResponseEntity<Object> confirm(@PathVariable String id) {
        return ResponseHandler.generateResponse(actions.confirm(CurrentUser.require(), id), "Action confirmed");
    }

    @PostMapping("/actions/{id}/cancel")
    public ResponseEntity<Object> cancel(@PathVariable String id) {
        return ResponseHandler.generateResponse(actions.cancel(CurrentUser.require(), id), "Action cancelled");
    }
}
