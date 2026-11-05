package com.ishita.tripcoordinatorplatform.feedback;

/**
 * What the screen sends when a traveller adds or dismisses a recommended place.
 * action is "added" or "dismissed"; reason (dismissals only) is "not_interested", "too_far", "too_expensive" or "already_been";
 * interest is one of our own interest categories and is optional.
 */
public record RecommendationFeedbackRequest(String placeId, String interest, String action, String reason) {}
