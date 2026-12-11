package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.TripPollOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TripPollOptionRepository extends JpaRepository<TripPollOption, Long> {

    List<TripPollOption> findByPoll_Trip_IdOrderById(Long tripId);

    List<TripPollOption> findByPoll_IdOrderById(Long pollId);

    Optional<TripPollOption> findByIdAndPoll_Id(Long id, Long pollId);
}
