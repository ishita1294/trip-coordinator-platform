package com.ishita.tripcoordinatorplatform.feedback;

import java.time.Instant;

public record RecommendationFeedbackView(String placeId, String interest, String action, String reason, Instant createdAt) {

    static RecommendationFeedbackView of(RecommendationFeedback saved) {
        return new RecommendationFeedbackView(saved.getPlaceId(), saved.getInterest(), lower(saved.getAction()),
                saved.getReason() == null ? null : lower(saved.getReason()), saved.getCreatedAt());
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(java.util.Locale.ROOT);
    }
}
