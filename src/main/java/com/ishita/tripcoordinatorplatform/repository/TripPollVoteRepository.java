package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripPollVote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TripPollVoteRepository extends JpaRepository<TripPollVote, Long> {

    List<TripPollVote> findByPoll_Trip_Id(Long tripId);

    List<TripPollVote> findByPoll_Id(Long pollId);

    Optional<TripPollVote> findByPoll_IdAndTripMember_Id(Long pollId, Long tripMemberId);

    List<TripPollVote> findByTripMember_Id(Long tripMemberId);
}
