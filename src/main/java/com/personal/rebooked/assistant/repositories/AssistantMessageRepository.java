package com.personal.rebooked.assistant.repositories;

import com.personal.rebooked.assistant.models.AssistantMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface AssistantMessageRepository extends MongoRepository<AssistantMessage, String> {
    /** Newest first. */
    List<AssistantMessage> findBySessionIdOrderBySeqDesc(String sessionId, Pageable pageable);

    List<AssistantMessage> findBySessionIdAndSeqLessThanOrderBySeqDesc(String sessionId, long seq, Pageable pageable);

    List<AssistantMessage> findBySessionIdAndRoleNotAndSeqLessThanOrderBySeqDesc(String sessionId,
                                                                                AssistantMessage.Role role, long seq,
                                                                                Pageable pageable);

    List<AssistantMessage> findBySessionIdAndRoleNotOrderBySeqDesc(String sessionId, AssistantMessage.Role role,
                                                                  Pageable pageable);

    void deleteBySessionId(String sessionId);

    void deleteByUserId(String userId);
}
