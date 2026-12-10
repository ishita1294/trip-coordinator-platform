package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.Commitment;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentContext;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentResolver;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.AreaTypes;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RouteEstimate;
import com.ishita.tripcoordinatorplatform.intelligence.routing.RoutingProvider;
import com.ishita.tripcoordinatorplatform.intelligence.routing.TravelMode;
import com.ishita.tripcoordinatorplatform.model.Activity;
import com.ishita.tripcoordinatorplatform.model.ActivityStatus;
import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemFlexibility;
import com.ishita.tripcoordinatorplatform.model.TripMemberRole;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import com.ishita.tripcoordinatorplatform.service.ActivityService;
import com.ishita.tripcoordinatorplatform.service.CodedStatusException;
import com.ishita.tripcoordinatorplatform.service.ItineraryItemService;
import com.ishita.tripcoordinatorplatform.service.ItineraryService;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Real blockers (closed, outside the free window, next booking unreachable) stop a plan; check-before-you-go notes never do.
 * A blocked plan says why in plain words and suggests a fix when one exists; no internal codes are shown.
 */
@Service
@Profile("!document-worker")
public class ExplorePlanService {
    /** visitAt (a 5-minute mark) is optional; when no stop has one the plan runs back to back. */
    public record Stop(String placeId, Long destinationId, Integer visitMinutes, Instant visitAt) {
    }

    public record Request(ExploreRequest context, List<Stop> stops) {}

    public record Apply(UUID requestId, boolean explicitlyApproved, String previewToken, Request plan) {}

    /** A time suggestion is only made for visits the traveller gave their own time. */
    public record Visit(String placeId, Long destinationId, String name, String timeZone, Instant startsAt,
            Instant endsAt, int visitMinutes, RouteEstimate inbound, List<PlaceCandidate.Attribution> attributions,
            String destinationRevision, List<String> warnings, List<String> problems, Instant suggestedAt, Conflict conflict,
            boolean usualHours) {
        Visit withSuggestedAt(Instant suggestion) {
            return new Visit(placeId, destinationId, name, timeZone, startsAt, endsAt, visitMinutes, inbound, attributions,
                    destinationRevision, warnings, problems, suggestion, conflict, usualHours);
        }

        Visit withoutProblems() {
            return new Visit(placeId, destinationId, name, timeZone, startsAt, endsAt, visitMinutes, inbound, attributions,
                    destinationRevision, warnings, List.of(), null, conflict, usualHours);
        }

        Visit withConflict(String problem, Conflict way) {
            return new Visit(placeId, destinationId, name, timeZone, startsAt, endsAt, visitMinutes, inbound, attributions,
                    destinationRevision, warnings, List.of(problem), suggestedAt, way, usualHours);
        }
    }

    public record Conflict(String otherPlaceId, String otherName, Instant otherStartsAt, Instant ownStartsAt, Instant moveOtherTo,
            Integer shorterMinutes, Instant shorterStartsAt) {}

    public record Clash(String firstPlaceId, String firstName, Instant firstStartsAt, String secondPlaceId, String secondName,
            Instant secondStartsAt, String sentence, Instant firstMovesTo, Instant secondMovesTo, Integer shorterMinutes,
            Instant shorterStartsAt) {}

    public record Preview(String token, String scheduleRevision, Instant expiresAt, String status, List<String> reasons,
            ExplorationStartPlanner.Plan start, List<Visit> visits, RouteEstimate onward,
            Instant requiredArrivalAt, Long remainingSeconds, Instant suggestedStart, List<String> planReasons,
            List<Clash> clashes) {}

    public record Added(UUID requestId, List<Long> itineraryItemIds) {}

    private final FreeTimeOpportunities opportunities;
    private final CommitmentResolver commitments;
    private final PlacesProvider places;
    private final RoutingProvider routes;
    private final GoogleRequestBudget budget;
    private final ExploreRequestGuard guard;
    private final TripAccessService access;
    private final TripRepository trips;
    private final DestinationRepository destinations;
    private final TripMemberRepository members;
    private final ActivityService activities;
    private final ItineraryService itineraries;
    private final ItineraryItemService items;
    private final PlanHasher hasher;
    private final PlanReceipts receipts;
    private final EntityManager persistence;
    private final TransactionTemplate transaction;
    @Value("${app.explore.location-max-age-seconds:300}")
    private int locationMaxAge = 300;

    public ExplorePlanService(FreeTimeOpportunities opportunities, CommitmentResolver commitments, PlacesProvider places,
            RoutingProvider routes, GoogleRequestBudget budget, ExploreRequestGuard guard, TripAccessService access,
            TripRepository trips, DestinationRepository destinations, TripMemberRepository members, ActivityService activities,
            ItineraryService itineraries, ItineraryItemService items, PlanHasher hasher, PlanReceipts receipts,
            PlatformTransactionManager manager,
            EntityManager persistence) {
        this.opportunities = opportunities;
        this.commitments = commitments;
        this.places = places;
        this.routes = routes;
        this.budget = budget;
        this.guard = guard;
        this.access = access;
        this.trips = trips;
        this.destinations = destinations;
        this.members = members;
        this.activities = activities;
        this.itineraries = itineraries;
        this.items = items;
        this.hasher = hasher;
        this.receipts = receipts;
        this.persistence = persistence;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(15);
    }

    private void authorize(Long trip, Long actor, Request plan) {
        if (plan == null || plan.context() == null || plan.context().userId() == null)
            throw invalid("Select a traveler and free window.");
        var traveler = access.requireEditor(trip, actor);
        if (!actor.equals(plan.context().userId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Explore only plans your own free time");
        if (traveler.getTrip().getTripType() == TripType.SOLO && traveler.getRole() != TripMemberRole.OWNER)
            throw invalid("A solo itinerary uses its owner as participant. Select that traveler.");
    }

    static void validate(Request plan) {
        if (plan == null || plan.context() == null)
            throw invalid("Select a free window.");
        ExploreRequestValidator.validate(plan.context());
        if (plan.context().opportunity() == null || plan.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED)
            throw invalid("Choose a bounded free window before adding activities.");
        if (plan.context().continuation() != null)
            throw invalid("A plan must use the current window, not a discovery continuation.");
        if (plan.stops() == null || plan.stops().isEmpty() || plan.stops().size() > 5)
            throw invalid("Select one to five activities in your preferred order.");
        var ids = new HashSet<String>();
        for (var stop : plan.stops())
            if (stop == null || !PlaceIds.isValid(stop.placeId())
                    || !ids.add(stop.placeId()) || stop.destinationId() == null || stop.destinationId() < 1
                    || stop.visitMinutes() == null || stop.visitMinutes() < 1 || stop.visitMinutes() > 1440)
                throw invalid("Choose distinct activities, an existing destination and an explicit 1–1440 minute visit for each.");
        VisitTimes.requireValid(plan.stops());
        var start = plan.context().startContext();
        if (start == null || start.requestedAt() == null)
            throw invalid("Choose an explicit future exploration start for the plan.");
    }

    private FreeTimeOpportunities.Snapshot snapshot(Long trip, ExploreRequest input) {
        return opportunities.snapshot(trip, input.userId(), ExploreRequestValidator.timeZoneClarifications(input),
                input.opportunity().completedAt(),
                input.opportunity().expectedEnds(), Instant.now());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Preview preview(Long trip, Long actor, Request plan) { return evaluate(trip, actor, plan, false); }

    // Never shorten a visit or reorder the stops to fit.
    private Preview evaluate(Long trip, Long actor, Request plan, boolean applying) {
        authorize(trip, actor, plan);
        validate(plan);
        Instant now = Instant.now();
        var input = plan.context();
        var snapshot = snapshot(trip, input);
        var selected = opportunities.require(snapshot.schedule(), input.opportunity());
        if ("ESTIMATED_AVAILABILITY".equals(selected.status()))
            return blocked(snapshot.schedule().revision(),
                    "This window depends on an estimated activity end. Resolve its completion or schedule before adding a fixed plan.");
        var requested = input.startContext().requestedAt();
        if (!requested.isAfter(now) || requested.isBefore(selected.earliestStart()) || !requested.isBefore(selected.latestEnd()))
            throw stale("The selected start is no longer in the future free window. Choose a new start and preview again.");
        try (var permit = guard.beginComparison(trip, actor, List.of(applying ? "ORDERED_PLAN_REVALIDATION" : "ORDERED_PLAN", plan), now)) {
            budget.begin("ordered-plan", actor);
            try {
                var request = OriginLocationResolver.resolve(input, places, budget);
                var observation = request.location();
                if (observation.observedAt().isBefore(now.minusSeconds(locationMaxAge))
                        || observation.observedAt().isAfter(now.plusSeconds(60))
                        || observation.accuracyMeters() != null && observation.accuracyMeters() > 500
                        || observation
                                .source() == LocationObservation.Source.DEVICE
                                && observation.accuracyMeters() == null)
                    return blocked(snapshot.schedule().revision(), "Refresh the starting location before relying on this plan.");
                var window = EndingLocationResolver.resolve(selected, request, now, places, budget);
                Commitment next = null;
                var boundary = window.constrainingCommitment();
                var override = request.commitmentOverride();
                if (override != null && (boundary == null || !Objects.equals(override.itineraryItemId(), boundary.itineraryItemId())))
                    throw invalid("Arrival context must belong to this window's next commitment.");
                if (boundary != null) {
                    var selection = override == null ? CommitmentContext.Selection.forItem(boundary.itineraryItemId())
                            : override.selection();
                    var resolution = commitments.resolveScheduled(snapshot.commitmentsWithId(boundary.itineraryItemId()),
                            new CommitmentContext(input.userId(), null, selection,
                                    ExploreRequestValidator.timeZoneClarifications(input)), requested, now.plusSeconds(40));
                    if (!resolution.status().equals("READY") || resolution.next() == null)
                        return blocked(snapshot.schedule().revision(),
                                "Clarify the next commitment's destination, timezone and required arrival.");
                    next = resolution.next();
                    if (!Objects.equals(next.startsAt(), boundary.start()))
                        throw stale("The commitment timezone changes this window. Refresh its availability first.");
                }
                var deadline = next == null || window.latestEnd().isBefore(next.requiredArrivalAt()) ? window.latestEnd()
                        : next.requiredArrivalAt();
                RoutingProvider routes = (from, to, mode, at, by) -> route(from, to, mode, at);
                var start = VisitTimes.isTimed(plan.stops())
                        ? ExplorationStartPlanner.calculateForTimedVisits(request, window, request.mode(), now, deadline, routes)
                        : ExplorationStartPlanner.calculate(request, window, request.mode(), input.departureAt(), now, deadline, routes);
                if (!start.status().equals("READY"))
                    return blocked(snapshot.schedule().revision(), String.join(" ", start.warnings()));
                var planner = new OrderedVisitPlanner(lookups(trip));
                var planned = planner.plan(plan.stops(), new OrderedVisitPlanner.Setup(request.location().coordinates(),
                        request.mode(), request.effectiveOnwardMode(request.mode()), start.explorationAt(), window.earliestStart(),
                        deadline, selected.latestEnd(), requested, next == null ? null : next.destination()));
                if (planned.blockedReason() != null)
                    return blocked(snapshot.schedule().revision(), planned.blockedReason());
                var visits = planned.visits();
                var reasons = new ArrayList<>(planned.reasons());
                Instant suggested = planned.suggestedStart();
                RouteEstimate onward = planned.onward();
                Instant at = planned.finishedAt();
                if (!snapshot(trip, input).schedule().revision().equals(snapshot.schedule().revision()))
                    throw stale("The itinerary changed during preview. Refresh the window.");
                authorize(trip, actor, plan);
                var status = reasons.isEmpty() ? "READY" : "REVIEW_REQUIRED";
                var expiry = now.plusSeconds(300);
                var firstDeparture = start.repositioning() == null ? visits.getFirst().inbound().departureAt()
                        : start.repositioning().departureAt();
                if (firstDeparture.isBefore(expiry))
                    expiry = firstDeparture;
                // Arrival at the origin may be "now" with no repositioning leg; it is not the visit schedule.
                var token = token(trip, actor, plan, snapshot.schedule().revision(), start, VisitTimes.isTimed(plan.stops()), visits,
                    onward,
                        deadline);
                permit.succeeded();
                boolean endsAtNextPlan = onward == null && next != null && next.hasLocation();
                Long secondsToDeadline = endsAtNextPlan ? null : Math.max(0, Duration.between(at, deadline).getSeconds());
                return new Preview(token, snapshot.schedule().revision(), expiry, status, List.copyOf(reasons), start, visits,
                        onward, deadline,
                        secondsToDeadline, suggested,
                        planned.planReasons(), planned.clashes());
            } finally {
                budget.end();
            }
        }
    }

    private OrderedVisitPlanner.Lookups lookups(Long trip) {
        return new OrderedVisitPlanner.Lookups() {
            @Override public PlaceCandidate place(String placeId) { return places.candidate(placeId); }
            @Override public Destination destination(Long id) { return ExplorePlanService.this.destination(trip, id); }
            @Override public String destinationRevision(Destination d) { return ExplorePlanService.this.destinationRevision(d); }
            @Override public Optional<RouteEstimate> route(Coordinates from,
                    Coordinates to, TravelMode travel, Instant leaveAt) {
                return ExplorePlanService.this.route(from, to, travel, leaveAt);
            }
        };
    }

    private Optional<RouteEstimate> route(Coordinates from,
            Coordinates to, TravelMode mode, Instant at) {
        return routes.route(from, to, mode, at, null);
    }

    static boolean validRoute(RouteEstimate r, TravelMode mode, Instant earliest) {
        return r.mode() == mode && !r.departureAt().isBefore(earliest) && !r.arrivalAt().isBefore(r.departureAt())
                && r.warnings().isEmpty();
    }

    record VisitCheck(String blocker, BlockerKind blockerKind, Instant opensAt, Instant closesAt, List<String> warnings,
            boolean usualHours) {
    }

    enum BlockerKind { CLOSED, CLOSES_EARLY, TOO_SHORT }

    static VisitCheck checkVisit(PlaceCandidate place, Instant start, Instant end, int minutes) {
        var warnings = new ArrayList<String>();
        // A walkable area has no ticket or hours, so there is nothing to confirm.
        if (AreaTypes.hasNoHoursOrTicket(place) && place.hours() == null)
            return new VisitCheck(null, null, null, null, warnings, false);
        if (place.admissionRequiresVerification())
            warnings.add("Entry is not confirmed: check tickets or seating before you go.");
        if (place.verifiedDuration() != null && place.durationSource() != null
                && place.verifiedDuration().compareTo(Duration.ofMinutes(minutes)) > 0)
            return new VisitCheck("needs longer than the visit you chose.", BlockerKind.TOO_SHORT, null, null, warnings, false);
        var hours = place.hours();
        boolean covered = hours != null && hours.coverageStart() != null && hours.coverageEnd() != null && hours.intervals() != null
                && !start.isBefore(hours.coverageStart()) && !end.isAfter(hours.coverageEnd());
        if (!covered) {
            warnings.add("Opening hours are not confirmed for this time: check them before you go.");
            return new VisitCheck(null, null, null, null, warnings, false);
        }
        if (hours.intervals().stream().anyMatch(i -> !start.isBefore(i.opensAt()) && !end.isAfter(i.closesAt()))) {
            boolean usual = hours.kindFor(end) == PlaceCandidate.HoursKind.USUAL;
            if (usual) warnings.add(USUAL_HOURS_NOTE);
            return new VisitCheck(null, null, null, null, warnings, usual);
        }
        var next = hours.intervals().stream().filter(i -> i.opensAt().isAfter(start)
                && Duration.between(i.opensAt(), i.closesAt()).compareTo(Duration.ofMinutes(minutes)) >= 0)
                .map(PlaceCandidate.OpeningInterval::opensAt).min(Comparator.naturalOrder());
        String zone = place.timeZone() == null ? "UTC" : place.timeZone();
        var openNow = intervalAt(hours, start);
        if (openNow.isPresent()) {
            Instant closes = openNow.get().closesAt();
            return new VisitCheck("closes at " + VisitWording.clock(closes, zone) + ", before the visit ends.",
                    BlockerKind.CLOSES_EARLY, next.orElse(null), closes, warnings, false);
        }
        String blocker = next.map(opens -> "is closed then. It opens at " + opensText(opens, zone) + ".")
                .orElse("is closed at that time.");
        return new VisitCheck(blocker, BlockerKind.CLOSED, next.orElse(null), null, warnings, false);
    }

    // The smallest visit a plan can hold: one 5-minute step.
    private static final int SHORTEST_VISIT_MINUTES = 5;

    public record PlanTimes(Instant startsAt, Instant endsAt) {}

    /** The visit as the plan will check it (start up, end down to 5-minute marks, not past closing); empty when too short or shut. */
    public static Optional<PlanTimes> planTimes(PlaceCandidate place, Instant start, Instant end) {
        // With no route there or back, a conditional visit has no times to plan.
        if (start == null || end == null)
            return Optional.empty();
        Instant begins = VisitTimes.roundUpToFiveMinutes(start);
        Instant ends = VisitTimes.roundDownToFiveMinutes(end);
        var hours = place.hours();
        boolean listed = hours != null && hours.intervals() != null;
        var open = listed ? intervalAt(hours, begins) : Optional.<PlaceCandidate.OpeningInterval>empty();
        if (open.isPresent() && open.get().closesAt().isBefore(ends))
            ends = VisitTimes.roundDownToFiveMinutes(open.get().closesAt());
        long minutes = Duration.between(begins, ends).toMinutes();
        if (minutes < SHORTEST_VISIT_MINUTES || !isOpenFor(place, begins, (int) minutes))
            return Optional.empty();
        return Optional.of(new PlanTimes(begins, ends));
    }

    private static Optional<PlaceCandidate.OpeningInterval> intervalAt(PlaceCandidate.OpeningHours hours, Instant at) {
        return hours.intervals().stream().filter(i -> !at.isBefore(i.opensAt()) && at.isBefore(i.closesAt())).findFirst();
    }

    /** True when a visit of this length from this start passes the hours check the plan runs, with the plan's end rounding. */
    public static boolean isOpenFor(PlaceCandidate place, Instant start, int minutes) {
        Instant ends = VisitTimes.roundUpToFiveMinutes(start.plusSeconds(minutes * 60L));
        return checkVisit(place, start, ends, minutes).blocker() == null;
    }

    static final String USUAL_HOURS_NOTE = "Based on usual opening hours - check closer to the date.";

    public static String savedNote(List<String> warnings) {
        return warnings == null || warnings.isEmpty() ? null : String.join(" ", warnings);
    }

    /** A note already there is not added twice, so applying a plan twice does not repeat it. */
    static String withSavedNote(String existing, List<String> warnings) {
        String note = savedNote(warnings);
        if (note == null) return existing;
        if (existing == null || existing.isBlank()) return note;
        return existing.contains(note) ? existing : existing.stripTrailing() + "\n\n" + note;
    }

    static String opensText(Instant opens, String zone) {
        var local = opens.atZone(ZoneId.of(zone));
        return local.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)) + " on "
                + local.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH));
    }

    static String label(PlaceCandidate place) {
        return place.name() + " ";
    }

    static Instant suggestion(Instant requested, Instant opensAt, Instant begins, Instant ends, Instant deadline, Instant windowEnd) {
        var wait = Duration.between(begins, opensAt);
        var moved = requested.plus(wait);
        return ends.plus(wait).isAfter(deadline) || !moved.isBefore(windowEnd) ? null : moved;
    }

    // Itinerary fields store local times without offsets; refuse intervals they would misrepresent.
    static void requireLocalInterval(Instant start, Instant end, String zone) {
        var z = ZoneId.of(zone);
        var a = start.atZone(z).toLocalDateTime();
        var b = end.atZone(z).toLocalDateTime();
        if (z.getRules().getValidOffsets(a).size() != 1 || z.getRules().getValidOffsets(b).size() != 1 || !b.isAfter(a)
                || !Duration.between(a, b).equals(Duration.between(start, end)))
            throw invalid(
                    "This visit crosses an ambiguous or offset-changing local schedule that existing itinerary fields cannot preserve. "
                            + "Choose another interval.");
    }

    private Destination destination(Long trip, Long id) {
        return destinations.findByIdAndTrip_Id(id, trip).orElseThrow(() -> invalid("Select an existing destination in this trip."));
    }

    private String destinationRevision(Destination d) {
        return hasher.hash(Arrays.asList(d.getId(), d.getName(), d.getCountry(), d.getTimezone(), d.getArrivalDate(),
                d.getDepartureDate()));
    }

    static final String STALE_PLAIN = "Something changed since your preview. Please preview again, then add.";

    private static final Logger LOG = LoggerFactory.getLogger(ExplorePlanService.class);

    private static final List<String> TOKEN_PARTS = List.of("plan", "schedule", "start", "visits", "onward", "deadline");

    /** For an all-timed plan the start is only "now", which changes every call, so only the repositioning leg counts. */
    String token(Long trip, Long actor, Request plan, String revision, ExplorationStartPlanner.Plan start, boolean timed,
            List<?> visits, RouteEstimate onward, Instant deadline) {
        var reposition = start.repositioning();
        Object startPart = timed
                ? List.of(reposition == null ? "" : List.of(reposition.mode(), reposition.distanceMeters()))
                : List.of(start.explorationAt(), reposition == null ? "" : reposition);
        var parts = List.of(List.of(trip, actor, plan), revision, startPart, visits, onward == null ? "" : onward, deadline);
        return parts.stream().map(part -> hasher.hash(part).substring(0, 12)).collect(Collectors.joining("."));
    }

    static void refuseIfStale(String previewToken, Preview fresh) {
        if (fresh.status().equals("READY") && Objects.equals(previewToken, fresh.token())) return;
        LOG.warn("EXPLORE plan add refused as stale: status={}, parts that differ from the preview={}", fresh.status(),
                differingParts(previewToken, fresh.token()));
        throw stale(fresh.reasons().isEmpty() ? STALE_PLAIN : String.join(" ", fresh.reasons()));
    }

    static List<String> differingParts(String previewed, String fresh) {
        if (previewed == null || fresh == null) return TOKEN_PARTS;
        var before = previewed.split("\\.");
        var now = fresh.split("\\.");
        List<String> differing = new ArrayList<>();
        for (int i = 0; i < TOKEN_PARTS.size(); i++)
            if (i >= before.length || i >= now.length || !before[i].equals(now[i])) differing.add(TOKEN_PARTS.get(i));
        return differing;
    }

    private Preview blocked(String revision, String reason) {
        return new Preview(null, revision, Instant.now(), "REVIEW_REQUIRED", List.of(reason), null, List.of(), null, null, null, null,
                List.of(reason), List.of());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Added apply(Long trip, Long actor, Apply command) {
        if (command == null || command.requestId() == null || !command.explicitlyApproved() || command.previewToken() == null)
            throw invalid("Explicitly approve a current preview before adding activities.");
        authorize(trip, actor, command.plan());
        validate(command.plan());
        String digest = hasher.hash(command.plan());
        // A lost response must return the original IDs, even if those items were later removed.
        var replay = receipts.find(trip, actor, command.requestId(), digest);
        if (replay != null)
            return replay;
        // Resolve provider calls before the database transaction starts.
        var fresh = evaluate(trip, actor, command.plan(), true);
        refuseIfStale(command.previewToken(), fresh);
        return transaction.execute(status -> {
            // Recheck under the lock: another save may have finished meanwhile.
            trips.lockForMembershipChange(trip).orElseThrow(() -> invalid("Trip unavailable."));
            // Discard cached reads so changed roles and destination fields are fetched again.
            persistence.clear();
            authorize(trip, actor, command.plan());
            var existing = receipts.find(trip, actor, command.requestId(), digest);
            if (existing != null)
                return existing;
            if (!Instant.now().isBefore(fresh.expiresAt()))
                throw stale("The planned departure has passed or the preview expired. Preview again.");
            opportunities.require(snapshot(trip, command.plan().context()).schedule(), command.plan().context().opportunity());
            var member = members.findByTrip_IdAndUser_Id(trip, command.plan().context().userId())
                    .orElseThrow(() -> invalid("The selected traveler no longer belongs to this trip."));
            itineraries.ensureItinerary(trip);
            var ids = new ArrayList<Long>();
            for (var visit : fresh.visits()) {
                var destination = destination(trip, visit.destinationId());
                if (!Objects.equals(destinationRevision(destination), visit.destinationRevision()))
                    throw stale("Destination dates or timezone changed. Preview again.");
                var saved = activities.createActivity(trip, destination.getId(), newActivity(visit));
                saved.setStatus(ActivityStatus.PLANNED);
                ids.add(items.createItineraryItem(trip, newItem(visit, saved.getId(), member.getId())).getId());
            }
            // Items and receipt commit together.
            receipts.save(trip, actor, command.requestId(), digest, ids);
            return new Added(command.requestId(), List.copyOf(ids));
        });
    }

    /** Stored instead of Google's place name; the place ID is kept. */
    public static final String STOP_LABEL = "Explore stop";

    public static Activity newStopActivity(String placeId) {
        var activity = new Activity();
        activity.setName(STOP_LABEL);
        activity.setGooglePlaceId(placeId);
        return activity;
    }

    public static Activity newStopActivity(String placeId, Integer visitMinutes) {
        var activity = newStopActivity(placeId);
        activity.setEstimatedDurationMinutes(visitMinutes);
        return activity;
    }

    static Activity newActivity(Visit visit) {
        var activity = newStopActivity(visit.placeId(), visit.visitMinutes());
        activity.setDescription(withSavedNote(null, visit.warnings()));
        return activity;
    }

    static CreateItineraryItemRequest newItem(Visit visit, Long activityId, Long memberId) {
        return newStopItem(activityId, LocalDateTime.ofInstant(visit.startsAt(), ZoneId.of(visit.timeZone())),
                LocalDateTime.ofInstant(visit.endsAt(), ZoneId.of(visit.timeZone())), visit.timeZone(), memberId);
    }

    public static CreateItineraryItemRequest newStopItem(Long activityId, LocalDateTime start, LocalDateTime end, String timeZone,
            Long memberId) {
        var item = new CreateItineraryItemRequest();
        item.setTitle(STOP_LABEL);
        item.setActivityId(activityId);
        item.setStartDateTime(start);
        item.setEndDateTime(end);
        item.setTimeZone(timeZone);
        // A place from a recommendation is a plan, not a booking, so it can still move.
        item.setFlexibility(ItineraryItemFlexibility.FLEXIBLE);
        item.setParticipantIds(List.of(memberId));
        return item;
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }

    static ResponseStatusException stale(String message) {
        return new CodedStatusException(HttpStatus.CONFLICT, "PREVIEW_STALE", message);
    }
}
