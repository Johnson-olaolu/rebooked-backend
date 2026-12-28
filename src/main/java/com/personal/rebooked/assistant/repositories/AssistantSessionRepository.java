package com.personal.rebooked.assistant.repositories;

import com.personal.rebooked.assistant.models.AssistantSession;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Date;
import java.util.List;
import java.util.Optional;

public interface AssistantSessionRepository extends MongoRepository<AssistantSession, String> {
    Page<AssistantSession> findByUserId(String userId, Pageable pageable);

    Optional<AssistantSession> findByIdAndUserId(String id, String userId);

    List<AssistantSession> findByUserId(String userId);

    List<AssistantSession> findTop200ByLastMessageAtBefore(Date cutoff);
}
