package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.AIConversation;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import java.util.*;

public interface AIConversationRepository extends JpaRepository<AIConversation,UUID> {
    Optional<AIConversation> findByIdAndOwner_Id(UUID id,Long ownerId);
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AIConversation c where c.id=:id and c.owner.id=:ownerId")
    Optional<AIConversation> lockOwner(@Param("id") UUID id,@Param("ownerId") Long ownerId);
    Optional<AIConversation> findByIdAndTrip_IdAndOwner_Id(UUID id,Long tripId,Long ownerId);
    Page<AIConversation> findByTrip_IdAndOwner_Id(Long tripId,Long ownerId,Pageable page);
    @Query("select c from AIConversation c where (:tripId is null or c.trip.id=:tripId) and c.owner.id=:ownerId and "
            + "(c.updatedAt>:cutoff or exists (select t.id from AIConversationTurn t where t.conversation=c and " +
                    "t.status=com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status.RUNNING and t.expiresAt>:now))")
    Page<AIConversation> findAvailable(@Param("tripId") Long tripId,@Param("ownerId") Long ownerId,
            @Param("cutoff") java.time.Instant cutoff,@Param("now") java.time.Instant now,Pageable page);
    @Query("select c.id from AIConversation c where c.updatedAt<=:cutoff and not exists "
            + "(select t.id from AIConversationTurn t where t.conversation=c and " +
                    "t.status=com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status.RUNNING and t.expiresAt>:now) order by " +
                    "c.id")
    List<UUID> findExpiredIds(@Param("cutoff") java.time.Instant cutoff,@Param("now") java.time.Instant now,Pageable page);
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AIConversation c where c.id=:id")
    Optional<AIConversation> lockById(@Param("id") UUID id);
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AIConversation c where c.id=:id and c.trip.id=:tripId and c.owner.id=:ownerId")
    Optional<AIConversation> lockOwned(@Param("id") UUID id,@Param("tripId") Long tripId,@Param("ownerId") Long ownerId);
}
