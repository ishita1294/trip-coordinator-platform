package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIMessageChange;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface AIMessageChangeRepository extends Repository<AIMessageChange, Long> {
    AIMessageChange saveAndFlush(AIMessageChange change);

    List<AIMessageChange> findByMessage_IdInOrderByMessage_IdAscPositionAsc(Collection<Long> messageIds);

    @Query("select c.tripId from AIMessageChange c where c.id = :id and c.message.conversation.id = :conversationId")
    Optional<Long> findTripInConversation(@Param("id") Long id, @Param("conversationId") UUID conversationId);

    // The lock makes a second click on the same change wait, then see that it is no longer pending.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AIMessageChange c where c.id = :id and c.message.conversation.id = :conversationId")
    Optional<AIMessageChange> lockInConversation(@Param("id") Long id, @Param("conversationId") UUID conversationId);
}
