package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripProposal;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface TripProposalRepository extends JpaRepository<TripProposal, Long> {

    List<TripProposal> findByTrip_IdOrderByCreatedAtDesc(Long tripId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TripProposal> findByIdAndTrip_Id(Long id, Long tripId);

    List<TripProposal> findByProposedBy_Id(Long tripMemberId);
}
