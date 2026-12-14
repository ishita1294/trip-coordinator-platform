package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripPoll;
import com.ishita.tripcoordinatorplatform.model.TripPollStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TripPollRepository extends JpaRepository<TripPoll, Long> {

    List<TripPoll> findByTrip_IdOrderByCreatedAtDesc(Long tripId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<TripPoll> findByIdAndTrip_Id(Long id, Long tripId);

    List<TripPoll> findByCreatedBy_Id(Long tripMemberId);

    List<TripPoll> findByStatusAndDecideByLessThanEqual(TripPollStatus status, Instant time);

    List<TripPoll> findByStatusAndWindowStartsAtLessThanEqual(TripPollStatus status, Instant time);

    List<TripPoll> findByCreatedBy_User_IdAndStatusAndWindowStartsAtAfter(Long userId, TripPollStatus status, Instant time);

    @Query("""
            SELECT p FROM TripPoll p, TripMember m
            WHERE m.trip = p.trip AND m.user.id = :userId AND p.status = :status AND p.decideBy > :now
              AND NOT EXISTS (SELECT v FROM TripPollVote v WHERE v.poll = p AND v.tripMember = m)
            ORDER BY p.decideBy
            """)
    List<TripPoll> findNotVotedOn(@Param("userId") Long userId, @Param("status") TripPollStatus status, @Param("now") Instant now);
}
