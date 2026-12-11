package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.PendingPlanChange;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PendingPlanChangeRepository extends JpaRepository<PendingPlanChange, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PendingPlanChange> findByItemId(Long itemId);

    List<PendingPlanChange> findBySendAtLessThanEqual(Instant time);
}
