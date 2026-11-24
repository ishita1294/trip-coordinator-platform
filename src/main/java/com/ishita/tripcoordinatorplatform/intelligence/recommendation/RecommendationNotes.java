package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import java.util.List;
import java.util.Map;

public record RecommendationNotes(boolean preferencesUsed, Map<String, PlaceFit> placeFits, List<String> travelModesNotApplied,
        int removedByPreferences, String searchSource, List<LeftOutByNotes> leftOutByNotes, List<String> notices,
        List<HiddenByAvoid> hiddenByAvoid, BeyondLimit beyondLimit, List<String> avoidedKinds) {

    public record BeyondLimit(Integer limitMinutes, List<Place> places) {
        public record Place(String name, String kind, long minutes, String mode) {}
    }

    public record HiddenByAvoid(String id, String name, String kind) {}

    public record LeftOutByNotes(VisitFeasibility candidate,
            String reason) {}

    /** aiChoseSentence true: no note means "nothing worth saying"; otherwise the screen falls back to the interest text. */
    public record PlaceFit(List<String> matchedInterests, String dietNote, String aiNote, boolean aiChoseSentence,
            String foundAs, String kindGroup, Integer kindLimit) {
    }
}
