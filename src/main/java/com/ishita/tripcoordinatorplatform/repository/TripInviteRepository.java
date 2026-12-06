package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripInvite;
import com.ishita.tripcoordinatorplatform.model.TripInviteStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface TripInviteRepository extends JpaRepository<TripInvite, Long> {

    List<TripInvite> findByTrip_IdOrderByCreatedAtDesc(Long tripId);

    List<TripInvite> findByEmailAndStatusOrderByCreatedAtDesc(String email, TripInviteStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TripInvite> findByIdAndTrip_IdAndStatus(Long id, Long tripId, TripInviteStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TripInvite> findByIdAndEmailAndStatus(Long id, String email, TripInviteStatus status);

    boolean existsByTrip_IdAndEmailAndStatus(Long tripId, String email, TripInviteStatus status);

    long countByTrip_IdAndStatus(Long tripId, TripInviteStatus status);
}
