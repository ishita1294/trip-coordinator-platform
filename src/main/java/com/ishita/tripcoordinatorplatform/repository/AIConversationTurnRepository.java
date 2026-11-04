package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIConversationTurn;
import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AIConversationTurnRepository extends JpaRepository<AIConversationTurn,Long> {
    boolean existsByConversation_IdAndStatusAndExpiresAtAfter(UUID conversationId,
            AIConversationTurn.Status status,java.time.Instant now);
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from AIConversationTurn t where t.conversation.id=:id")
    void deleteForConversation(@org.springframework.data.repository.query.Param("id") UUID id);
    Optional<AIConversationTurn> findByConversation_IdAndRequestId(UUID conversationId,UUID requestId);
}
