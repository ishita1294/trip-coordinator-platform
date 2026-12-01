package com.ishita.tripcoordinatorplatform.notification;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {
    List<PushSubscription> findByUserId(Long userId);

    Optional<PushSubscription> findByEndpoint(String endpoint);

    long countByUserId(Long userId);

    @Transactional
    @Modifying
    @Query("delete from PushSubscription s where s.userId = :userId and s.endpoint = :endpoint")
    int deleteForUser(@Param("userId") Long userId, @Param("endpoint") String endpoint);

    // New transaction: it runs just after a commit, where joining the finished one would lose the delete.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Modifying
    @Query("delete from PushSubscription s where s.id = :id")
    int deleteBySubscriptionId(@Param("id") Long id);
}
