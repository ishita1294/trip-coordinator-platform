package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripPoll;
import com.ishita.tripcoordinatorplatform.model.TripPollStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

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
}
