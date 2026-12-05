package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIMessagePlace;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface AIMessagePlaceRepository extends Repository<AIMessagePlace, Long> {
    AIMessagePlace saveAndFlush(AIMessagePlace place);

    @Query("select p.placeId from AIMessagePlace p where p.message.conversation.id = :conversationId "
            + "and p.message.placesWindowId = :windowId order by p.message.id desc, p.position asc")
    List<String> placeIdsShownFor(@Param("conversationId") UUID conversationId, @Param("windowId") String windowId);

    List<AIMessagePlace> findByMessage_IdInOrderByMessage_IdAscPositionAsc(Collection<Long> messageIds);
}
