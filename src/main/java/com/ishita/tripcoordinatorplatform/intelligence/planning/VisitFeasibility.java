package com.ishita.tripcoordinatorplatform.intelligence.planning;

import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.DeparturePlanner.DeparturePlan;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import java.time.Instant;
import java.util.List;

public record VisitFeasibility(PlaceCandidate place, Status status, Instant visitStartsAt, Instant visitEndsAt,
        Long availableVisitMinutes, RouteEstimate outbound, DeparturePlan returnPlan,
        List<Reason> reasons, String explanation, ExplanationKind explanationKind) {
    public enum Status { FEASIBLE, CONDITIONAL, INFEASIBLE }

    public record Reason(String code, String detail) {}
    public VisitFeasibility(PlaceCandidate place, Status status, Instant visitStartsAt, Instant visitEndsAt,
            Long availableVisitMinutes, RouteEstimate outbound, DeparturePlan returnPlan,
            List<Reason> reasons, String explanation) {
        this(place, status, visitStartsAt, visitEndsAt, availableVisitMinutes, outbound, returnPlan,
                reasons, explanation, ExplanationKind.ACTIVITY_SENTENCE);
    }

    public VisitFeasibility explained(String text) {
        return new VisitFeasibility(place, status, visitStartsAt, visitEndsAt, availableVisitMinutes,
                outbound, returnPlan, reasons, text, ExplanationKind.ACTIVITY_SENTENCE);
    }
}
