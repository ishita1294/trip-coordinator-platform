package com.ishita.tripcoordinatorplatform.repository;

import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;


public interface ItineraryItemRepository extends JpaRepository<ItineraryItem, Long> {

    @org.springframework.data.jpa.repository.EntityGraph(type = org.springframework.data.jpa.repository.EntityGraph.EntityGraphType.LOAD,
            attributePaths = {"reservation", "activity.destination"})
    List<ItineraryItem> findByItinerary_Trip_IdOrderByStartDateTime(Long tripId);

    @org.springframework.data.jpa.repository.EntityGraph(type = org.springframework.data.jpa.repository.EntityGraph.EntityGraphType.LOAD,
            attributePaths = {"reservation"})
    List<ItineraryItem> findByItinerary_Trip_IdAndIdIn(Long tripId, Collection<Long> ids);

    Optional<ItineraryItem> findByIdAndItinerary_Trip_Id(
            Long itemId,
            Long tripId
    );

    List<ItineraryItem> findByItinerary_Trip_IdAndStartDateTimeAndEndDateTime(
            Long tripId,
            LocalDateTime startDateTime,
            LocalDateTime endDateTime
    );
}
