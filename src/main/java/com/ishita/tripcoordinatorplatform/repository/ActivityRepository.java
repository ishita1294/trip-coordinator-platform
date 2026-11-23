package com.ishita.tripcoordinatorplatform.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.ishita.tripcoordinatorplatform.model.Activity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ActivityRepository extends JpaRepository<Activity, Long> {

    List<Activity> findByTrip_IdAndDestination_Id(Long tripId, Long destinationId);

    @Query(
            "select a.googlePlaceId from Activity a where a.trip.id = :tripId and a.googlePlaceId is not null")
    List<String> placeIdsOnTrip(@Param("tripId") Long tripId);

}