package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIMessage;
import org.springframework.data.repository.Repository;
import org.springframework.data.domain.Pageable;
import java.util.*;

/**
 * Saves new messages and reads conversation history. Existing messages are not edited through this
 * repository.
 */
public interface AIMessageRepository extends Repository<AIMessage,Long> {
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from AIMessage m where m.conversation.id=:id")
    void deleteForConversation(@org.springframework.data.repository.query.Param("id") UUID id);
    AIMessage saveAndFlush(AIMessage message);
    Optional<AIMessage> findByConversation_IdAndSequence(UUID conversationId,long sequence);
    List<AIMessage> findByConversation_IdOrderBySequenceDesc(UUID conversationId,Pageable page);
    List<AIMessage> findByConversation_IdAndSequenceGreaterThanOrderBySequenceAsc(UUID conversationId,long sequence,Pageable page);
}
