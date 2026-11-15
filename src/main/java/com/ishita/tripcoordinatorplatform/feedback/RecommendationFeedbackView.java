package com.ishita.tripcoordinatorplatform.feedback;

import java.time.Instant;

/** A saved piece of feedback as shown back to the screen. */
public record RecommendationFeedbackView(String placeId, String interest, String action, String reason, Instant createdAt) {

    /** Builds the view, using the same lower-case words the screen sends. */
    static RecommendationFeedbackView of(RecommendationFeedback saved) {
        return new RecommendationFeedbackView(saved.getPlaceId(), saved.getInterest(), lower(saved.getAction()),
                saved.getReason() == null ? null : lower(saved.getReason()), saved.getCreatedAt());
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(java.util.Locale.ROOT);
    }
}
