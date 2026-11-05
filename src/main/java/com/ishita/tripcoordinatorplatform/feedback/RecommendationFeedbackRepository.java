package com.ishita.tripcoordinatorplatform.feedback;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Finds a traveller's feedback on recommended places. */
public interface RecommendationFeedbackRepository extends JpaRepository<RecommendationFeedback, Long> {
    Optional<RecommendationFeedback> findByUserIdAndTripIdAndPlaceIdAndAction(
            Long userId, Long tripId, String placeId, RecommendationFeedback.Action action);

    /** Places to hide: everything dismissed on this trip, plus anything the traveller has already been to on any trip. */
    @Query("""
            select distinct f.placeId from RecommendationFeedback f
            where f.userId = :userId and f.action = com.ishita.tripcoordinatorplatform.feedback.RecommendationFeedback.Action.DISMISSED
              and (f.tripId = :tripId
                   or f.reason = com.ishita.tripcoordinatorplatform.feedback.RecommendationFeedback.Reason.ALREADY_BEEN)
            order by f.placeId""")
    List<String> placesToHide(Long userId, Long tripId);
}
