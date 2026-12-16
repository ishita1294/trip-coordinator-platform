package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantExplore;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Error;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreGroup;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreStatus;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Failure;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.GroupOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreLookups;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreRequest;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreResponse;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.model.Reservation;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferencesService;
import com.ishita.tripcoordinatorplatform.repository.AIMessagePlaceRepository;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AssistantExploreSearch {
    // The plan preview needs a start that is still in the future when it runs.
    private static final Duration PLAN_START_DELAY = Duration.ofMinutes(5);
    // Same shortest window as the Explore tab (SHORTEST_WINDOW_MINUTES in frontend/src/utils/windowLength.js).
    private static final Duration SHORTEST_WINDOW = Duration.ofMinutes(15);
    private static final Set<String> USABLE_STAGES = Set.of("SUITABLE", "VERIFY_DETAILS", "FEASIBLE", "CONDITIONAL");
    // The most evaluated place IDs ExploreRequestValidator accepts.
    private static final int MAX_EXCLUDED_PLACES = 100;
    private static final Logger log = LoggerFactory.getLogger(AssistantExploreSearch.class);
    static final DateTimeFormatter START_FORMAT = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private static final String WINDOWS_CHANGED =
            "The free-time windows have changed since the last search, for example because something was added to the itinerary.";
    private static final Failure START_NOT_FOUND =
            new Failure(Error.START_NOT_FOUND, "No place was found for that starting point. Ask the traveller again where they will start.");
    private static final Failure LIMIT_REACHED =
            new Failure(Error.LIMIT_REACHED, "The search limit for this conversation has been reached. Try again later.");
    private static final Failure RATE_LIMITED = new Failure(Error.LIMIT_REACHED, "Too many searches right now; try again later.");
    private static final Failure UNAVAILABLE = new Failure(Error.UNAVAILABLE, "The places service is unavailable right now.");
    private final TripAccessService access;
    private final FreeTimeOpportunities opportunities;
    private final TravellerPreferencesService preferences;
    private final ExploreService explore;
    private final AIMessagePlaceRepository shownPlaces;
    private final ReservationRepository reservations;
    private final ExploreLookups lookups;
    private final DestinationRepository destinations;
    private final FreeTogetherService freeTogether;
    private final GroupExploreService groupExplore;
    private final Clock clock;
    private final int searchesPerHour;
    // In memory per server, like ExploreRequestGuard.
    private final Map<UUID, Deque<Instant>> recentSearches = new HashMap<>();

    public AssistantExploreSearch(TripAccessService access, FreeTimeOpportunities opportunities,
            TravellerPreferencesService preferences, ExploreService explore, AIMessagePlaceRepository shownPlaces,
            ReservationRepository reservations, ExploreLookups lookups, DestinationRepository destinations, FreeTogetherService freeTogether,
            GroupExploreService groupExplore, ObjectProvider<Clock> clocks,
            @Value("${app.ai.assistant.explore-searches-per-hour:3}") int searchesPerHour) {
        if (searchesPerHour < 1)
            throw new IllegalArgumentException("Invalid Ask AI Explore search limit");
        this.access = access;
        this.opportunities = opportunities;
        this.preferences = preferences;
        this.explore = explore;
        this.shownPlaces = shownPlaces;
        this.reservations = reservations;
        this.lookups = lookups;
        this.destinations = destinations;
        this.freeTogether = freeTogether;
        this.groupExplore = groupExplore;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.searchesPerHour = searchesPerHour;
    }

    public Result search(Long tripId, Long actorId, UUID conversationId, ExploreSearch call) {
        if (tripId == null)
            return new Failure(Error.INVALID_ARGUMENT, "This conversation has no trip to search in.");
        access.requireMembership(tripId, actorId);
        Instant now = clock.instant();
        var windows = usableWindows(tripId, actorId, now);
        var usable = windows.usable();
        if (usable.isEmpty())
            return new Failure(Error.NO_FREE_TIME, "There is no free-time window to search. Ask the traveller to check their itinerary.");
        if (call.windowId() == null && usable.size() > 1)
            return chooseWindow(usable, List.of());
        var chosen = choose(usable, call.windowId());
        if (chosen == null)
            return chooseWindow(usable, List.of(WINDOWS_CHANGED));
        ExploreRequest.StartContext start = null;
        if (call.startAt() != null) {
            try {
                start = new ExploreRequest.StartContext(null, null, null, startInstant(chosen, call.startAt(), now), null);
            } catch (IllegalArgumentException | DateTimeException invalid) {
                return new Failure(Error.INVALID_ARGUMENT, invalid.getMessage());
            }
        }
        var startLookup = lookUpStart(tripId, actorId, conversationId, now, chosen.localDate(), call.startFrom());
        if (startLookup.failure() != null)
            return startLookup.failure();
        String startPlaceId = startLookup.placeId();
        var hotel = startPlaceId == null ? hotelBefore(tripId, chosen) : null;
        var request = AssistantExplore.request(actorId, chosen, windows.revision(), preferences.effective(tripId, actorId), now, start,
                hotel, startPlaceId);
        if (request.isEmpty())
            return new Failure(Error.NO_START_POINT, "No starting point could be found for this window.");
        if (call.startFrom() == null && !allowSearch(conversationId, now))
            return LIMIT_REACHED;
        try {
            var search = call.activity() == null ? request.get() : request.get().withPreference(call.activity());
            var response = explore.explore(tripId, search.withEvaluatedPlaceIds(alreadyShown(conversationId, chosen.id())), actorId, true);
            if (response.arrivalDeadlinePassed())
                return new Failure(Error.NO_FREE_TIME, "There is no free time left: it is time to head to the next plan.");
            var dropped = new TreeMap<String, Integer>();
            var outcome = AssistantExplore.result(response, AssistantExplore.window(chosen), startPlaceId, dropped, hotel != null);
            logCounts(response, call.startAt(), dropped, outcome.places().size());
            return outcome;
        } catch (IllegalArgumentException | DateTimeException invalid) {
            // With a requested start, the message says what is wrong with it, for example that it is too early to arrive.
            return new Failure(Error.INVALID_ARGUMENT, start == null ? "This search was not accepted." : invalid.getMessage());
        } catch (ProviderUnavailableException unavailable) {
            return UNAVAILABLE;
        } catch (ResponseStatusException refused) {
            if (refused.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS)
                return RATE_LIMITED;
            throw refused;
        }
    }

    private record StartLookup(String placeId, Failure failure) {}

    private StartLookup lookUpStart(Long tripId, Long actorId, UUID conversationId, Instant now, LocalDate date, String startFrom) {
        if (startFrom == null)
            return new StartLookup(null, null);
        // Looking up the start is a paid Google call, so it counts against the same limit as a search.
        if (!allowSearch(conversationId, now))
            return new StartLookup(null, LIMIT_REACHED);
        try {
            var placeId = lookups.origins(tripId, actorId, startQuery(tripId, date, startFrom), actorId, null, null, null)
                    .stream().map(PlaceDestination::id).filter(PlaceIds::isValid).findFirst().orElse(null);
            return placeId == null ? new StartLookup(null, START_NOT_FOUND) : new StartLookup(placeId, null);
        } catch (ProviderUnavailableException unavailable) {
            return new StartLookup(null, UNAVAILABLE);
        } catch (ResponseStatusException refused) {
            return new StartLookup(null, refused.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS ? RATE_LIMITED : UNAVAILABLE);
        }
    }

    public Result searchGroup(Long tripId, Long actorId, UUID conversationId, ExploreGroup call) {
        if (tripId == null)
            return new Failure(Error.INVALID_ARGUMENT, "This conversation has no trip to search in.");
        Instant now = clock.instant();
        var free = freeTogether.read(actorId, tripId, now);
        var windows = free.days().stream()
                .flatMap(day -> day.everyoneFree().stream().map(window -> new ExploreWindow(day.date() + "|" + window.localEnd(), day.date(),
                        day.timeZone(), window.localStart(), window.localEnd(), window.minutes(day.timeZone()))))
                .toList();
        if (windows.isEmpty())
            return new Failure(Error.NO_FREE_TIME, "There is no time when everyone is free. Ask the traveller to check the group's plans.");
        if (call.windowId() == null && windows.size() > 1)
            return new GroupOutcome(ExploreStatus.CHOOSE_WINDOW, null, null, windows, List.of(), List.of(), null);
        var chosen = call.windowId() == null ? windows.getFirst()
                : windows.stream().filter(window -> window.id().equals(call.windowId())).findFirst().orElse(null);
        if (chosen == null)
            return new Failure(Error.CONFLICT, WINDOWS_CHANGED + " Call again without a windowId to list them.");
        var startLookup = lookUpStart(tripId, actorId, conversationId, now, chosen.date(), call.startFrom());
        if (startLookup.failure() != null)
            return startLookup.failure();
        String startPlaceId = startLookup.placeId();
        var request = new GroupExploreService.Request(chosen.date(), chosen.localStart(), chosen.localEnd(), startPlaceId, call.activity());
        try {
            // Asking for a meeting point is not a search. With a start to look up, the search was counted already.
            if (call.startFrom() == null) {
                if (groupExplore.needsMeetingPoint(tripId, actorId, request, free, now))
                    return new GroupOutcome(ExploreStatus.NEEDS_MEETING_POINT, chosen.id(), chosen.timeZone(), List.of(), List.of(),
                            List.of(), chosen);
                if (!allowSearch(conversationId, now))
                    return LIMIT_REACHED;
            }
            var found = groupExplore.find(tripId, actorId, request, free, now);
            var result = found.result();
            return new GroupOutcome(result.status(), chosen.id(), result.timeZone(), List.of(), found.modelPlaces(), result.places(), chosen);
        } catch (ProviderUnavailableException unavailable) {
            return UNAVAILABLE;
        } catch (CodedStatusException refused) {
            return new Failure(Error.CONFLICT, refused.getReason());
        } catch (ResponseStatusException refused) {
            if (refused.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS)
                return RATE_LIMITED;
            throw refused;
        }
    }

    private Reservation hotelBefore(Long tripId, FreeTimeOpportunities.Opportunity window) {
        if (window.before() != null || window.suggestedOrigin() != null)
            return null;
        return NightlyHomeBase.hotelForNight(window.localDate().minusDays(1), reservations.findByTrip_Id(tripId)).orElse(null);
    }

    // Places saved for earlier messages in this conversation for the same free window, newest first, within the most Explore accepts.
    private List<String> alreadyShown(UUID conversationId, String windowId) {
        var ids = new LinkedHashSet<>(shownPlaces.placeIdsShownFor(conversationId, windowId));
        return ids.stream().limit(MAX_EXCLUDED_PLACES).toList();
    }

    // Counts only, so a short result can be traced to the search or to the result step without place names or IDs.
    private static void logCounts(ExploreResponse response, String startAt, Map<String, Integer> dropped, int returned) {
        var found = response.discovery();
        var stages = new TreeMap<String, Integer>();
        var reasons = new TreeMap<String, Integer>();
        if (found != null) {
            for (var decision : found.decisions()) {
                stages.merge(decision.stage(), 1, Integer::sum);
                if (USABLE_STAGES.contains(decision.stage()))
                    continue;
                decision.reasons().stream().filter(reason -> !reason.startsWith("PROVIDER_ACTIVITY_EVIDENCE"))
                        .forEach(reason -> reasons.merge(reason, 1, Integer::sum));
            }
        }
        log.info("Ask AI explore search startAt={} discovered={} evaluated={} remaining={} stages={} reasons={} dropped={} returned={}",
                startAt == null ? "none" : startAt, found == null ? 0 : found.discovered(),
                found == null ? 0 : found.evaluatedPlaceIds().size(),
                found == null ? 0 : found.remaining(), stages, reasons, dropped, returned);
    }

    // The window's own clock decides the time. A time the clock skips or repeats is refused, never guessed.
    private static Instant startInstant(FreeTimeOpportunities.Opportunity window, String text, Instant now) {
        LocalTime time;
        try {
            time = LocalTime.parse(text, START_FORMAT);
        } catch (DateTimeException invalid) {
            throw new IllegalArgumentException("The start time must be a 24-hour time such as 18:30.");
        }
        var zone = ZoneId.of(window.timeZone());
        var earliest = now.isAfter(window.earliestStart()) ? now : window.earliestStart();
        var first = window.localEarliestStart().toLocalDate();
        for (int day = 0; day < 2; day++) {
            var local = first.plusDays(day).atTime(time);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() != 1)
                throw new IllegalArgumentException("That clock time does not exist or happens twice that day. Ask for another time.");
            var at = local.toInstant(offsets.getFirst());
            if (!at.isBefore(earliest) && at.isBefore(window.latestEnd()))
                return at;
        }
        var from = earliest.atZone(zone).toLocalTime().format(START_FORMAT);
        var to = window.latestEnd().atZone(zone).toLocalTime().format(START_FORMAT);
        throw new IllegalArgumentException("The start time must be from " + from + " to " + to + " in this window and not in the past.");
    }

    private static ExploreOutcome chooseWindow(List<FreeTimeOpportunities.Opportunity> usable, List<String> notes) {
        return new ExploreOutcome(ExploreStatus.CHOOSE_WINDOW, null, null, usable.stream().map(AssistantExplore::window).toList(),
                List.of(), notes, List.of(), Map.of(), false, null, null);
    }

    public ExploreRequest planContext(Long tripId, Long actorId, String windowId, String startAt, String startPlaceId) {
        if (startPlaceId != null && !PlaceIds.isValid(startPlaceId))
            throw new IllegalArgumentException("That starting point is not valid.");
        access.requireMembership(tripId, actorId);
        Instant now = clock.instant();
        var windows = usableWindows(tripId, actorId, now);
        var chosen = windowId == null ? null : choose(windows.usable(), windowId);
        if (chosen == null)
            throw new IllegalArgumentException("That free-time window is not available.");
        Instant requestedAt = now.plus(PLAN_START_DELAY);
        if (requestedAt.isBefore(chosen.earliestStart()))
            requestedAt = chosen.earliestStart();
        if (startAt != null) {
            try {
                requestedAt = startInstant(chosen, startAt, now.plus(PLAN_START_DELAY));
            } catch (IllegalArgumentException | DateTimeException stale) {
                // A saved start that no longer fits the window, or is already past, falls back to the usual start.
            }
        }
        if (!requestedAt.isBefore(chosen.latestEnd()))
            throw new IllegalArgumentException("This window ends too soon to plan.");
        var start = new ExploreRequest.StartContext(null, null, null, requestedAt, null);
        return AssistantExplore.request(actorId, chosen, windows.revision(), preferences.effective(tripId, actorId), now, start,
                startPlaceId == null ? hotelBefore(tripId, chosen) : null, startPlaceId)
                .orElseThrow(() -> new IllegalArgumentException("This window has no start point."));
    }

    private record UsableWindows(String revision, List<FreeTimeOpportunities.Opportunity> usable) {}

    private UsableWindows usableWindows(Long tripId, Long actorId, Instant now) {
        var schedule = opportunities.read(tripId, actorId, Map.of(), now);
        var usable = schedule.opportunities().stream().filter(window -> usable(window, now)).toList();
        return new UsableWindows(schedule.revision(), usable);
    }

    // A window that Explore would refuse to search is not offered.
    private static boolean usable(FreeTimeOpportunities.Opportunity window, Instant now) {
        return !"CLARIFICATION_REQUIRED".equals(window.status()) && !"CALENDAR_NEEDS_TIMEZONE".equals(window.status())
                && window.earliestStart() != null && window.latestEnd() != null && window.latestEnd().isAfter(now)
                && Duration.between(window.earliestStart(), window.latestEnd()).compareTo(SHORTEST_WINDOW) >= 0;
    }

    private static FreeTimeOpportunities.Opportunity choose(List<FreeTimeOpportunities.Opportunity> usable, String windowId) {
        if (windowId == null)
            return usable.getFirst();
        for (var window : usable) {
            if (window.id().equals(windowId))
                return window;
        }
        return null;
    }

    // Adds the trip destination the window falls in, so a vague start is looked up in the right city.
    private String startQuery(Long tripId, LocalDate date, String startFrom) {
        return DestinationDays.covering(destinations.findByTrip_Id(tripId), date)
                .map(destination -> startFrom + ", " + destination.getName() + ", " + destination.getCountry()).orElse(startFrom);
    }

    private synchronized boolean allowSearch(UUID conversationId, Instant now) {
        recentSearches.values().forEach(starts -> starts.removeIf(at -> !at.isAfter(now.minusSeconds(3600))));
        recentSearches.values().removeIf(Deque::isEmpty);
        var starts = recentSearches.computeIfAbsent(conversationId, ignored -> new ArrayDeque<>());
        if (starts.size() >= searchesPerHour)
            return false;
        starts.addLast(now);
        return true;
    }
}
