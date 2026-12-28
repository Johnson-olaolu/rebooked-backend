package com.personal.rebooked.assistant.repositories;

import com.personal.rebooked.assistant.models.PendingAction;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PendingActionRepository extends MongoRepository<PendingAction, String> {
    Optional<PendingAction> findByIdAndUserId(String id, String userId);

    List<PendingAction> findByIdIn(Collection<String> ids);

    void deleteBySessionId(String sessionId);

    void deleteByUserId(String userId);
}
