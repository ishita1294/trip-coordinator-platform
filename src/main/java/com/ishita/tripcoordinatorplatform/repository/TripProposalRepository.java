package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.model.TripProposal;
import com.ishita.tripcoordinatorplatform.model.TripProposalStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TripProposalRepository extends JpaRepository<TripProposal, Long> {

    List<TripProposal> findByTrip_IdOrderByCreatedAtDesc(Long tripId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TripProposal> findByIdAndTrip_Id(Long id, Long tripId);

    List<TripProposal> findByProposedBy_Id(Long tripMemberId);

    @Query("""
            SELECT p FROM TripProposal p, TripMember m
            WHERE m.trip = p.trip AND m.user.id = :userId AND p.status = :status
              AND NOT EXISTS (SELECT v FROM TripProposalVote v WHERE v.proposal = p AND v.tripMember = m)
            ORDER BY p.createdAt
            """)
    List<TripProposal> findNotVotedOn(@Param("userId") Long userId, @Param("status") TripProposalStatus status);

    @Query("""
            SELECT p FROM TripProposal p, TripMember m
            WHERE m.trip = p.trip AND m.user.id = :userId AND m.role = :role AND p.status = :status
              AND (SELECT COUNT(v) FROM TripProposalVote v WHERE v.proposal = p)
                  = (SELECT COUNT(other) FROM TripMember other WHERE other.trip = p.trip)
            ORDER BY p.createdAt
            """)
    List<TripProposal> findVotedOnByEveryone(@Param("userId") Long userId, @Param("role") TripMemberRole role,
                                             @Param("status") TripProposalStatus status);
}
