package com.personal.rebooked.assistant.actions;

import com.personal.rebooked.assistant.AssistantProperties;
import com.personal.rebooked.assistant.agent.ConversationMemory;
import com.personal.rebooked.assistant.dto.ActionView;
import com.personal.rebooked.assistant.models.ActionType;
import com.personal.rebooked.assistant.models.AssistantSession;
import com.personal.rebooked.assistant.models.PendingAction;
import com.personal.rebooked.assistant.repositories.AssistantSessionRepository;
import com.personal.rebooked.assistant.repositories.PendingActionRepository;
import com.personal.rebooked.exception.ApiException;
import com.personal.rebooked.user.models.User;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;

import java.util.Date;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Only the owner can confirm, an action runs at most once, and a failure never reports success (§25d). */
class ActionServiceTest {
    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final PendingActionRepository repository = mock(PendingActionRepository.class);
    private final AssistantSessionRepository sessions = mock(AssistantSessionRepository.class);
    private final ActionExecutor executor = mock(ActionExecutor.class);
    private final ConversationMemory memory = mock(ConversationMemory.class);
    private final ActionService service = new ActionService(mongo, repository, sessions, executor, memory,
            new AssistantProperties());

    private static User user(String id) {
        User u = new User();
        u.setId(id);
        return u;
    }

    private static PendingAction action(PendingAction.Status status) {
        PendingAction a = new PendingAction();
        a.setId("a1");
        a.setUserId("owner");
        a.setSessionId("s1");
        a.setType(ActionType.SAVE_BOOK);
        a.setSummary("Save “Purple Hibiscus”");
        a.setStatus(status);
        a.setExpiresAt(new Date(System.currentTimeMillis() + 60_000));
        return a;
    }

    private void claimReturns(PendingAction claimed) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(PendingAction.class))).thenReturn(claimed);
    }

    @Test
    void theOwnerConfirmsAndTheServiceCallRunsOnce() {
        PendingAction claimed = action(PendingAction.Status.EXECUTING);
        claimReturns(claimed);
        when(executor.execute(claimed, user("owner"))).thenReturn(Map.of("message", "Saved to your list"));
        AssistantSession session = new AssistantSession();
        when(sessions.findById("s1")).thenReturn(Optional.of(session));

        ActionView view = service.confirm(user("owner"), "a1");

        assertThat(view.status()).isEqualTo(PendingAction.Status.EXECUTED);
        verify(executor, times(1)).execute(claimed, user("owner"));
        verify(memory).note(eq(session), contains("Done: Saved to your list"), eq("a1"));
    }

    @Test
    void someoneElsesActionIsNotFound() {
        claimReturns(null);
        when(repository.findByIdAndUserId("a1", "intruder")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirm(user("intruder"), "a1"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(executor);
    }

    @Test
    void aSecondConfirmIsAConflict() {
        claimReturns(null);
        when(repository.findByIdAndUserId("a1", "owner")).thenReturn(Optional.of(action(PendingAction.Status.EXECUTED)));

        assertThatThrownBy(() -> service.confirm(user("owner"), "a1"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("already confirmed");
                });
        verifyNoInteractions(executor);
    }

    @Test
    void anExpiredActionSaysSo() {
        claimReturns(null);
        PendingAction stale = action(PendingAction.Status.PENDING);
        stale.setExpiresAt(new Date(System.currentTimeMillis() - 1000));
        when(repository.findByIdAndUserId("a1", "owner")).thenReturn(Optional.of(stale));

        assertThatThrownBy(() -> service.confirm(user("owner"), "a1")).hasMessageContaining("expired");
    }

    @Test
    void aServiceErrorMarksTheActionFailedWithTheReason() {
        PendingAction claimed = action(PendingAction.Status.EXECUTING);
        claimReturns(claimed);
        when(executor.execute(any(), any())).thenThrow(new ApiException(HttpStatus.BAD_REQUEST, "Validation failed",
                Map.of("price", "Price is required to publish")));
        when(sessions.findById("s1")).thenReturn(Optional.of(new AssistantSession()));

        ActionView view = service.confirm(user("owner"), "a1");

        assertThat(view.status()).isEqualTo(PendingAction.Status.FAILED);
        assertThat(view.result()).containsEntry("message", "Validation failed");
        assertThat(view.result().get("errors")).isEqualTo(Map.of("price", "Price is required to publish"));
        verify(memory).note(any(), contains("but it failed"), eq("a1"));
    }
}
