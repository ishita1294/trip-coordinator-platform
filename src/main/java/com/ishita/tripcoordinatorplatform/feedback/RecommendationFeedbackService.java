package com.ishita.tripcoordinatorplatform.feedback;

import com.ishita.tripcoordinatorplatform.preferences.PreferenceChecks;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saves what a traveller did with recommended places and works out which places to hide next time.
 * Every method takes the signed-in person's id; the caller checks they belong to the trip.
 */
@Service
public class RecommendationFeedbackService {
    private static final int LONGEST_PLACE_ID = 255;
    private final RecommendationFeedbackRepository feedback;

    public RecommendationFeedbackService(RecommendationFeedbackRepository feedback) {
        this.feedback = feedback;
    }

    /** Checks and saves one piece of feedback. Saving the same place and action again updates it instead of adding a row. */
    @Transactional
    public RecommendationFeedbackView save(Long tripId, Long userId, RecommendationFeedbackRequest sent) {
        if (sent == null)
            throw new IllegalArgumentException("Send the place and what you did with it.");
        String placeId = checkPlaceId(sent.placeId());
        var action = parse(RecommendationFeedback.Action.class, "action", sent.action());
        if (action == null)
            throw new IllegalArgumentException("Say what you did with the place: added or dismissed.");
        var reason = parse(RecommendationFeedback.Reason.class, "reason", sent.reason());
        if (reason != null && action != RecommendationFeedback.Action.DISMISSED)
            throw new IllegalArgumentException("A reason can only be given when a place is dismissed.");
        var row = feedback.findByUserIdAndTripIdAndPlaceIdAndAction(userId, tripId, placeId, action)
                .orElseGet(() -> new RecommendationFeedback(userId, tripId, placeId, action));
        row.update(checkInterest(sent.interest()), reason);
        return RecommendationFeedbackView.of(feedback.save(row));
    }

    /** Takes back a dismissal on this trip. Nothing happens if the place was not dismissed. */
    @Transactional
    public void undoDismissal(Long tripId, Long userId, String placeId) {
        feedback.findByUserIdAndTripIdAndPlaceIdAndAction(userId, tripId, placeId, RecommendationFeedback.Action.DISMISSED)
                .ifPresent(feedback::delete);
    }

    /** The place IDs to leave out of this trip's recommendations for this person. */
    @Transactional(readOnly = true)
    public List<String> placesToHide(Long tripId, Long userId) {
        return feedback.placesToHide(userId, tripId);
    }

    private static String checkPlaceId(String placeId) {
        if (placeId == null || placeId.isBlank() || placeId.length() > LONGEST_PLACE_ID || !placeId.equals(placeId.trim())
                || placeId.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("Send the place ID of the place, with no spaces.");
        return placeId;
    }

    private static String checkInterest(String interest) {
        if (interest == null)
            return null;
        String tidy = interest.trim().toLowerCase(Locale.ROOT);
        if (!PreferenceChecks.INTERESTS.contains(tidy))
            throw new IllegalArgumentException("'" + interest + "' is not an interest. Use one of: "
                    + PreferenceChecks.INTERESTS.stream().sorted().toList() + ".");
        return tidy;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String field, String word) {
        if (word == null)
            return null;
        try {
            return Enum.valueOf(type, word.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            var allowed = java.util.Arrays.stream(type.getEnumConstants()).map(e -> e.name().toLowerCase(Locale.ROOT)).toList();
            throw new IllegalArgumentException("'" + word + "' is not a choice for " + field + ". Use one of: " + allowed + ".");
        }
    }
}
