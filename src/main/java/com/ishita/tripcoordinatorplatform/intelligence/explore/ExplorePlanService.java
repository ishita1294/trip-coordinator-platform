package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.*;
import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.places.*;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.routing.*;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.*;
import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import com.ishita.tripcoordinatorplatform.service.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Checks the user's ordered visits and adds them together only after explicit approval.
 * Travel and place lookups finish before the saving transaction starts. */
@Service
@Profile("!document-worker")
public class ExplorePlanService {
    /** One activity the user wants to add to the plan: a place, its destination and how many minutes to stay. */
    public record Stop(String placeId, Long destinationId, Integer visitMinutes) {}

    /** The Explore context and the chosen stops, in the user's order. */
    public record Request(ExploreRequest context, List<Stop> stops) {}

    /** The user's approval to add a previewed plan, with a request ID so a retry is recognized. */
    public record Apply(UUID requestId, boolean explicitlyApproved, String previewToken, Request plan) {}

    /** One planned visit with its place, local time zone, start and end. */
    public record Visit(String placeId, Long destinationId, String name, String timeZone, Instant startsAt,
            Instant endsAt, int visitMinutes, RouteEstimate inbound, List<PlaceCandidate.Attribution> attributions,
            String destinationRevision) {}

    /** What adding the plan would do: the visits, the schedule revision it was based on and a token that must be sent back to apply it. */
    public record Preview(String token, String scheduleRevision, Instant expiresAt, String status, List<String> reasons,
            ExplorationStartPlanner.Plan start, List<Visit> visits, RouteEstimate onward,
            Instant requiredArrivalAt, Long remainingSeconds) {}

    /** The itinerary items created for a request. */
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
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;
    private final jakarta.persistence.EntityManager persistence;
    private final TransactionTemplate transaction;
    @org.springframework.beans.factory.annotation.Value("${app.explore.location-max-age-seconds:300}")
    private int locationMaxAge = 300;

    /** Creates the service with the schedule, commitment, places, routing and itinerary helpers it needs. */
    public ExplorePlanService(FreeTimeOpportunities opportunities, CommitmentResolver commitments, PlacesProvider places,
            RoutingProvider routes, GoogleRequestBudget budget, ExploreRequestGuard guard, TripAccessService access,
            TripRepository trips, DestinationRepository destinations, TripMemberRepository members, ActivityService activities,
            ItineraryService itineraries, ItineraryItemService items, JdbcTemplate jdbc, JsonMapper mapper,
            PlatformTransactionManager manager,
            jakarta.persistence.EntityManager persistence) {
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
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.persistence = persistence;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(15);
    }

    // The acting editor and the traveler whose free time is used are separate identities.
    private void authorize(Long trip, Long actor, Request plan) {
        if (plan == null || plan.context() == null || plan.context().userId() == null)
            throw invalid("Select a traveler and free window.");
        access.requireEditor(trip, actor);
        var traveler = access.requireMember(trip, plan.context().userId());
        if (traveler.getTrip().getTripType() == TripType.SOLO && traveler.getRole() != TripMemberRole.OWNER)
            throw invalid("A solo itinerary uses its owner as participant. Select that traveler.");
    }

    /** Checks a plan: a bounded window selected, no discovery continuation, and one to five stops. */
    static void validate(Request plan) {
        if (plan == null || plan.context() == null)
            throw invalid("Select a free window.");
        ExploreService.validate(plan.context());
        if (plan.context().opportunity() == null || plan.context().workflow() == ExploreRequest.Workflow.OPEN_ENDED)
            throw invalid("Choose a bounded free window before adding activities.");
        if (plan.context().continuation() != null)
            throw invalid("A plan must use the current window, not a discovery continuation.");
        if (plan.stops() == null || plan.stops().isEmpty() || plan.stops().size() > 5)
            throw invalid("Select one to five activities in your preferred order.");
        var ids = new HashSet<String>();
        for (var stop : plan.stops())
            if (stop == null || stop.placeId() == null || !stop.placeId().matches("[A-Za-z0-9_-]{1,255}")
                    || !ids.add(stop.placeId()) || stop.destinationId() == null || stop.destinationId() < 1
                    || stop.visitMinutes() == null || stop.visitMinutes() < 1 || stop.visitMinutes() > 1440)
                throw invalid("Choose distinct activities, an existing destination and an explicit 1–1440 minute visit for each.");
        var start = plan.context().startContext();
        if (start == null || start.requestedAt() == null)
            throw invalid("Choose an explicit future exploration start for the plan.");
    }

    /** The time-zone answers the user gave for itinerary items, keyed by item. */
    private Map<Long, String> zones(ExploreRequest input) {
        var result = new TreeMap<Long, String>();
        if (input.timeZoneClarifications() != null)
            input.timeZoneClarifications().forEach(c -> result.put(c.itineraryItemId(), c.timeZone()));
        return result;
    }

    // Read the current participant schedule, retaining the same explicit clarifications as discovery.
    private FreeTimeOpportunities.Snapshot snapshot(Long trip, ExploreRequest input) {
        return opportunities.snapshot(trip, input.userId(), zones(input), input.opportunity().completedAt(),
                input.opportunity().expectedEnds(), Instant.now());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Preview preview(Long trip, Long actor, Request plan) { return evaluate(trip, actor, plan, false); }

    // Preview and Add use this same complete check. Never shorten a visit or reorder the stops to fit.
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
                                .source() == com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation.Source.DEVICE
                                && observation.accuracyMeters() == null)
                    return blocked(snapshot.schedule().revision(), "Refresh the starting location before relying on this plan.");
                var window = EndingLocationResolver.resolve(selected, request, now, places, budget);
                Commitment next = null;
                var boundary = window.constrainingCommitment();
                var override = request.commitmentOverride();
                if (override != null && (boundary == null || !Objects.equals(override.itineraryItemId(), boundary.itineraryItemId())))
                    throw invalid("Arrival context must belong to this window's next commitment.");
                if (boundary != null) {
                    var selection = override == null ? new CommitmentContext.Selection(boundary.itineraryItemId(), null, null, null, null)
                            : new CommitmentContext.Selection(override.itineraryItemId(), override.destination(), override.timeZone(),
                                    override.arrivalLeadMinutes(), override.placeId());
                    var resolution = commitments.resolveScheduled(
                            snapshot.commitments().stream().filter(i -> i.id().equals(boundary.itineraryItemId())).toList(),
                            new CommitmentContext(input.userId(), null, selection, zones(input)), requested, now.plusSeconds(40));
                    if (!resolution.status().equals("READY") || resolution.next() == null || resolution.next().destination() == null)
                        return blocked(snapshot.schedule().revision(),
                                "Clarify the next commitment's destination, timezone and required arrival.");
                    next = resolution.next();
                    if (!Objects.equals(next.startsAt(), boundary.start()))
                        throw stale("The commitment timezone changes this window. Refresh its availability first.");
                }
                var deadline = next == null || window.latestEnd().isBefore(next.requiredArrivalAt()) ? window.latestEnd()
                        : next.requiredArrivalAt();
                var start = ExplorationStartPlanner.calculate(request, window, request.mode(), input.departureAt(), now, deadline,
                        (from, to, mode, at, by) -> route(from, to, mode, at));
                if (!start.status().equals("READY"))
                    return blocked(snapshot.schedule().revision(), String.join(" ", start.warnings()));
                var visits = new ArrayList<Visit>();
                var reasons = new ArrayList<String>();
                Instant at = start.explorationAt();
                var from = request.location().coordinates();
                for (var stop : plan.stops()) {
                    var place = places.candidate(stop.placeId());
                    if (place == null || !stop.placeId().equals(place.id()) || place.coordinates() == null || place.name() == null
                            || place.name().isBlank())
                        throw new ProviderUnavailableException(
                                "A selected activity could not be verified; no alternative was substituted.");
                    var destination = destination(trip, stop.destinationId());
                    if (place.timeZone() == null || !ZoneId.getAvailableZoneIds().contains(place.timeZone())
                            || !place.timeZone().equals(destination.getTimezone()))
                        return blocked(snapshot.schedule().revision(),
                                "The activity timezone is unknown or differs from the selected trip destination. Clarify the destination "
                                        + "first.");
                    var inbound = route(from, place.coordinates(), request.mode(), at);
                    if (inbound.isEmpty() || !validRoute(inbound.get(), request.mode(), at))
                        return blocked(snapshot.schedule().revision(),
                                "Travel to a selected activity is unavailable or has unresolved warnings.");
                    Instant begins = inbound.get().arrivalAt();
                    Instant ends = begins.plusSeconds(stop.visitMinutes() * 60L);
                    var problem = visitProblem(place, begins, ends, stop.visitMinutes());
                    if (problem != null)
                        reasons.add("Activity " + (visits.size() + 1) + ": " + problem);
                    if (begins.isBefore(window.earliestStart()) || ends.isAfter(deadline))
                        reasons.add("Activity " + (visits.size() + 1) + " exceeds the free window or required arrival deadline.");
                    requireLocalInterval(begins, ends, place.timeZone());
                    if (begins.atZone(ZoneId.of(place.timeZone())).toLocalDate().isBefore(destination.getArrivalDate())
                            || destination.getDepartureDate() != null
                                    && ends.atZone(ZoneId.of(place.timeZone())).toLocalDate().isAfter(destination.getDepartureDate()))
                        reasons.add("Activity " + (visits.size() + 1) + " is outside the selected destination's established dates.");
                    visits.add(new Visit(place.id(), stop.destinationId(), place.name(), place.timeZone(), begins, ends,
                            stop.visitMinutes(), inbound.get(), place.attributions(), destinationRevision(destination)));
                    from = place.coordinates();
                    at = ends;
                }
                RouteEstimate onward = null;
                if (next != null) {
                    var leg = route(from, next.destination(), request.effectiveOnwardMode(request.mode()), at);
                    if (leg.isEmpty() || !validRoute(leg.get(), request.effectiveOnwardMode(request.mode()), at))
                        reasons.add("Travel to the next commitment is unavailable or has unresolved warnings.");
                    else {
                        onward = leg.get();
                        if (onward.arrivalAt().isAfter(deadline))
                            reasons.add("The ordered plan cannot reach the next commitment by its required arrival.");
                        at = onward.arrivalAt();
                    }
                }
                if (!snapshot(trip, input).schedule().revision().equals(snapshot.schedule().revision()))
                    throw stale("The itinerary changed during preview. Refresh the window.");
                authorize(trip, actor, plan);
                var status = reasons.isEmpty() ? "READY" : "REVIEW_REQUIRED";
                var expiry = now.plusSeconds(300);
                var firstDeparture = start.repositioning() == null ? visits.getFirst().inbound().departureAt()
                        : start.repositioning().departureAt();
                if (firstDeparture.isBefore(expiry))
                    expiry = firstDeparture;
                // Arrival-at-origin may be "now" without a repositioning leg. It is not the chosen visit schedule.
                var token = hash(List.of(trip, actor, plan, snapshot.schedule().revision(), start.explorationAt(),
                        start.repositioning() == null ? "" : start.repositioning(), visits, onward == null ? "" : onward, deadline));
                permit.succeeded();
                return new Preview(token, snapshot.schedule().revision(), expiry, status, List.copyOf(reasons), start, List.copyOf(visits),
                        onward, deadline,
                        onward == null && next != null ? null : Math.max(0, Duration.between(at, deadline).getSeconds()));
            } finally {
                budget.end();
            }
        }
    }

    private Optional<RouteEstimate> route(com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates from,
            com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates to, TravelMode mode, Instant at) {
        return routes.route(from, to, mode, at, null);
    }

    /** True when a route uses the requested mode, leaves no earlier than allowed, arrives after it leaves and carries no warnings. */
    static boolean validRoute(RouteEstimate r, TravelMode mode, Instant earliest) {
        return r.mode() == mode && !r.departureAt().isBefore(earliest) && !r.arrivalAt().isBefore(r.departureAt())
                && r.warnings().isEmpty();
    }

    /**
     * Returns a plain reason why the visit cannot be relied on (too short for the required duration, entry needs verification, or opening
     * hours do not cover it), or null when there is none.
     */
    static String visitProblem(PlaceCandidate place, Instant start, Instant end, int minutes) {
        if (place.verifiedDuration() != null && place.durationSource() != null
                && place.verifiedDuration().compareTo(Duration.ofMinutes(minutes)) > 0)
            return "The chosen visit is shorter than the documented required duration.";
        if (place.admissionRequiresVerification())
            return "Admission availability requires verification; opening hours alone do not establish entry.";
        var hours = place.hours();
        if (hours == null || hours.coverageStart() == null || hours.coverageEnd() == null || hours.intervals() == null
                || start.isBefore(hours.coverageStart()) || end.isAfter(hours.coverageEnd()))
            return "Date-specific opening hours do not cover the complete visit.";
        if (hours.intervals().stream().noneMatch(i -> !start.isBefore(i.opensAt()) && !end.isAfter(i.closesAt())))
            return "The full chosen visit is not within one published opening interval. No visit was shortened or moved.";
        return null;
    }

    // Existing itinerary fields store local times without offsets. Refuse intervals they would misrepresent.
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

    /** Finds a destination of this trip or refuses the request. */
    private Destination destination(Long trip, Long id) {
        return destinations.findByIdAndTrip_Id(id, trip).orElseThrow(() -> invalid("Select an existing destination in this trip."));
    }

    /** A fingerprint of a destination's name, country, time zone and dates, to notice when it changed. */
    private String destinationRevision(Destination d) {
        return hash(Arrays.asList(d.getId(), d.getName(), d.getCountry(), d.getTimezone(), d.getArrivalDate(), d.getDepartureDate()));
    }

    /** A fingerprint of the plan that does not depend on map order, so a retry on another server recognizes the same plan. */
    private String hash(Object value) {
        // A retry on another API instance must identify the same plan despite map iteration order.
        // Sort object keys only; the user's activity order stays unchanged.
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writer()
                    .with(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(value)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A preview that adds nothing and says why review is required. */
    private Preview blocked(String revision, String reason) {
        return new Preview(null, revision, Instant.now(), "REVIEW_REQUIRED", List.of(reason), null, List.of(), null, null, null);
    }

    /**
     * Adds the previewed activities to the itinerary after explicit approval. A retry with the same request returns the originally created
     * items.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Added apply(Long trip, Long actor, Apply command) {
        if (command == null || command.requestId() == null || !command.explicitlyApproved() || command.previewToken() == null)
            throw invalid("Explicitly approve a current preview before adding activities.");
        authorize(trip, actor, command.plan());
        validate(command.plan());
        String digest = hash(command.plan());
        // A lost response must return the original IDs, even if those items were later removed.
        var replay = receipt(trip, actor, command.requestId(), digest);
        if (replay != null)
            return replay;
        // Re-resolve every provider dependency before starting the database transaction.
        var fresh = evaluate(trip, actor, command.plan(), true);
        if (!fresh.status().equals("READY") || !Objects.equals(command.previewToken(), fresh.token()))
            throw stale(
                    fresh.reasons().isEmpty() ? "Travel, place or schedule information changed. Preview the plan again before adding it."
                            : String.join(" ", fresh.reasons()));
        return transaction.execute(status -> {
            // Hold the trip lock and recheck: another save may have finished while this one waited.
            trips.lockForMembershipChange(trip).orElseThrow(() -> invalid("Trip unavailable."));
            // This saving transaction has no pending changes. Discard earlier cached reads
            // so changed membership roles and destination fields are fetched again.
            persistence.clear();
            authorize(trip, actor, command.plan());
            var existing = receipt(trip, actor, command.requestId(), digest);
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
                var activity = new Activity();
                activity.setName(visit.name());
                activity.setEstimatedDurationMinutes(visit.visitMinutes());
                var saved = activities.createActivity(trip, destination.getId(), activity);
                saved.setStatus(ActivityStatus.PLANNED);
                var item = new CreateItineraryItemRequest();
                item.setTitle(visit.name());
                item.setActivityId(saved.getId());
                item.setStartDateTime(LocalDateTime.ofInstant(visit.startsAt(), ZoneId.of(visit.timeZone())));
                item.setEndDateTime(LocalDateTime.ofInstant(visit.endsAt(), ZoneId.of(visit.timeZone())));
                item.setFlexibility(ItineraryItemFlexibility.FIXED);
                item.setParticipantIds(List.of(member.getId()));
                ids.add(items.createItineraryItem(trip, item).getId());
            }
            // Items and the success receipt commit together. Any exception rolls back the whole plan.
            jdbc.update(
                    "INSERT INTO explore_plan_applications(trip_id,actor_id,request_id,request_sha256,itinerary_item_ids) VALUES (?,?,?,?,"
                            + "?)",
                    trip, actor, command.requestId(), digest, mapper.writeValueAsString(ids));
            return new Added(command.requestId(), List.copyOf(ids));
        });
    }

    // A submission key belongs to one actor, trip and exact plan; it cannot approve different content.
    private Added receipt(Long trip, Long actor, UUID id, String digest) {
        return jdbc.query(
                "SELECT request_sha256,itinerary_item_ids FROM explore_plan_applications WHERE trip_id=? AND actor_id=? AND request_id=?",
                rs -> {
                    if (!rs.next())
                        return null;
                    if (!digest.equals(rs.getString(1)))
                        throw stale("This submission ID already belongs to a different plan.");
                    var values = mapper.readTree(rs.getString(2));
                    var ids = new ArrayList<Long>();
                    values.forEach(n -> ids.add(n.asLong()));
                    return new Added(id, List.copyOf(ids));
                }, trip, actor, id);
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }

    private static ResponseStatusException stale(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
}
