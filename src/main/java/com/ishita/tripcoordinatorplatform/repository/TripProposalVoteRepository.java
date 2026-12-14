package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripProposalVote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TripProposalVoteRepository extends JpaRepository<TripProposalVote, Long> {

    List<TripProposalVote> findByProposal_Trip_Id(Long tripId);

    Optional<TripProposalVote> findByProposal_IdAndTripMember_Id(Long proposalId, Long tripMemberId);

    List<TripProposalVote> findByTripMember_Id(Long tripMemberId);

    List<TripProposalVote> findByProposal_Id(Long proposalId);

    long countByProposal_Id(Long proposalId);
}
