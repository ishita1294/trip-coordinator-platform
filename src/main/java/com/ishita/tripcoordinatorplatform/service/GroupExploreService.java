package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantExplore;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExplorePlace;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreStatus;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreRequest;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreResponse;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.FeasibilityEngine;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Boundary;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Opportunity;
import com.ishita.tripcoordinatorplatform.intelligence.planning.VisitFeasibility;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.DietRules;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.GroupPreferences;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.InterestSearchMap;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationContext;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.RecommendationService;
import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferences;
import com.ishita.tripcoordinatorplatform.preferences.TravellerPreferencesService;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.response.GroupExplorePlace;
import com.ishita.tripcoordinatorplatform.util.Hashes;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Explore for a whole group, in a time when every member is free. The answer doesn't show anyone's preferences, except that a diet
 * check names the people it is for.
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class GroupExploreService {
    private static final int MAX_WARNINGS = 5;

    /** The window is one that free-together returned. */
    public record Request(@NotNull LocalDate date, @NotNull LocalDateTime windowStart, @NotNull LocalDateTime windowEnd,
            String startPlaceId, ExplorePreference activity) {}

    public record Result(ExploreStatus status, String timeZone, List<GroupExplorePlace> places, int leftOutCount, List<String> notes) {}

    // modelPlaces are what Ask AI shows its model: no names, no diet checks, nothing about anyone.
    public record Found(Result result, List<ExplorePlace> modelPlaces) {}

    private record Person(Long userId, String name, TravellerPreferences preferences) {}

    /** The shared window as a schedule Explore can search, with the plan everyone comes from if there is one. */
    private record ChosenWindow(FreeTimeOpportunities.Snapshot snapshot, Boundary previous, boolean remindAboutNextPlans) {
        Opportunity window() {
            return snapshot.schedule().opportunities().getFirst();
        }
    }

    private final FreeTogetherService freeTogether;
    private final TripMemberRepository members;
    private final TravellerPreferencesService preferences;
    private final RecommendationService recommendations;
    private final ExploreService explore;
    private final DestinationRepository destinations;
    private final Clock clock;

    public GroupExploreService(FreeTogetherService freeTogether, TripMemberRepository members, TravellerPreferencesService preferences,
            RecommendationService recommendations, ExploreService explore, DestinationRepository destinations,
            ObjectProvider<Clock> clocks) {
        this.freeTogether = freeTogether;
        this.members = members;
        this.preferences = preferences;
        this.recommendations = recommendations;
        this.explore = explore;
        this.destinations = destinations;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    public Result search(Long tripId, Long actorId, Request request) {
        Instant now = clock.instant();
        return find(tripId, actorId, request, freeTogether.read(actorId, tripId, now), now).result();
    }

    public boolean needsMeetingPoint(Long tripId, Long actorId, Request request, FreeTogetherService.FreeDaysWithSchedules free,
            Instant now) {
        return startRequest(actorId, chosenWindow(tripId, actorId, request, free, now), preferences.effective(tripId, actorId), now,
                request.startPlaceId()).isEmpty();
    }

    public Found find(Long tripId, Long actorId, Request request, FreeTogetherService.FreeDaysWithSchedules free, Instant now) {
        var chosen = chosenWindow(tripId, actorId, request, free, now);
        var people = members.findByTrip_Id(tripId).stream().sorted(Comparator.comparing(TripMember::getId))
                .map(member -> person(tripId, member)).toList();
        var everyone = people.stream().map(Person::preferences).toList();
        if (GroupPreferences.sharedModes(everyone).isEmpty())
            throw new CodedStatusException(HttpStatus.CONFLICT, "NO_SHARED_TRAVEL_MODE",
                    "There's no way of getting around that everyone accepts. Check travel modes in your preferences.");
        var combined = GroupPreferences.combine(everyone);

        var window = chosen.window();
        var search = startRequest(actorId, chosen, combined, now, request.startPlaceId());
        if (search.isEmpty())
            return new Found(new Result(ExploreStatus.NEEDS_MEETING_POINT, window.timeZone(), List.of(), 0, List.of()), List.of());

        var context = recommendations.contextForGroup(tripId, people.stream().map(Person::userId).toList(), combined);
        ExploreRequest exploreRequest = request.activity() == null ? search.get() : search.get().withPreference(request.activity());
        var response = explore.exploreForGroup(tripId, exploreRequest, actorId, context,
                new ExploreService.SuppliedSchedule(chosen.snapshot(), () -> unchangedSchedule(tripId, actorId, request, chosen)));
        return result(tripId, chosen, people, combined, context, response);
    }

    private static Optional<ExploreRequest> startRequest(Long actorId, ChosenWindow chosen, TravellerPreferences preferences, Instant now,
            String startPlaceId) {
        return AssistantExplore.request(actorId, withPrevious(chosen.window(), chosen.previous()), chosen.snapshot().schedule().revision(),
                preferences, now, null, null, startPlaceId);
    }

    // Explore would notice the new revision itself, but with a different error from the one for a window that has gone.
    private FreeTimeOpportunities.Snapshot unchangedSchedule(Long tripId, Long actorId, Request request, ChosenWindow before) {
        Instant now = clock.instant();
        var latest = chosenWindow(tripId, actorId, request, freeTogether.read(actorId, tripId, now), now).snapshot();
        if (!latest.schedule().revision().equals(before.snapshot().schedule().revision()))
            throw windowChanged();
        return latest;
    }

    private Person person(Long tripId, TripMember member) {
        Long userId = member.getUser().getId();
        return new Person(userId, member.getUser().getDisplayName(), preferences.effective(tripId, userId));
    }

    private ChosenWindow chosenWindow(Long tripId, Long actorId, Request request, FreeTogetherService.FreeDaysWithSchedules free,
            Instant now) {
        var day = free.days().stream().filter(d -> d.date().equals(request.date())).findFirst()
                .orElseThrow(GroupExploreService::windowChanged);
        var window = matchingWindow(day, request, now);
        ZoneId zone = ZoneId.of(day.timeZone());
        Instant start = window.localStart().atZone(zone).toInstant();
        Instant end = window.localEnd().atZone(zone).toInstant();

        var schedules = free.schedules();
        var memberWindows = schedules.values().stream().map(snapshot -> windowAround(snapshot.schedule(), start, end)).toList();
        Boundary previous = samePlan(memberWindows, Opportunity::before);
        Boundary next = samePlan(memberWindows, Opportunity::constrainingCommitment);
        var mine = schedules.get(actorId);
        // With nowhere to route to, the search just finishes when the window does.
        if (next != null && next.coordinates() == null && !canLookUp(mine, next))
            next = null;
        // The search already leaves time to reach a next plan that everyone shares.
        boolean remind = next == null && schedules.values().stream().flatMap(snapshot -> snapshot.commitments().stream())
                .anyMatch(plan -> laterThatDay(plan, window));

        String revision = Hashes.sha256Hex(request.date() + ":" + request.windowEnd() + ":"
                + schedules.values().stream().map(snapshot -> snapshot.schedule().revision()).collect(Collectors.joining(":")));
        var opportunity = new Opportunity("group-" + request.windowEnd(), request.date(), zone.getId(), start, end,
                window.minutes(day.timeZone()), null, null, null, "NEEDS_ROUTE_EVALUATION", List.of(),
                window.localStart(), window.localEnd(), "DAY_START", !window.localEnd().toLocalDate().equals(request.date()), next);
        var schedule = new FreeTimeOpportunities.Schedule(tripId, actorId, mine.schedule().tripStart(), mine.schedule().tripEnd(),
                revision, now, List.of(opportunity), List.of(), mine.schedule().hours(), mine.schedule().hoursVersion());
        return new ChosenWindow(new FreeTimeOpportunities.Snapshot(schedule, mine.commitments(), Map.of()), previous, remind);
    }

    // Explore can find the location from a saved place ID or a typed address.
    private static boolean canLookUp(FreeTimeOpportunities.Snapshot snapshot, Boundary plan) {
        return snapshot.commitmentsWithId(plan.itineraryItemId()).stream()
                .anyMatch(item -> item.googlePlaceId() != null || StringUtils.hasText(item.address()));
    }

    // For a window that runs past midnight, "that day" lasts until the window ends.
    private static boolean laterThatDay(CommitmentReader.Scheduled plan, FreeTogetherService.Window window) {
        LocalDateTime start = plan.start();
        return start != null && start.isAfter(window.localStart())
                && (start.toLocalDate().equals(window.localStart().toLocalDate()) || !start.isAfter(window.localEnd()));
    }

    private static FreeTogetherService.Window matchingWindow(FreeTogetherService.Day day, Request request, Instant now) {
        return day.everyoneFree().stream()
                .filter(w -> w.localEnd().equals(request.windowEnd()))
                .filter(w -> sameStart(w.localStart(), request.windowStart(), LocalDateTime.ofInstant(now, ZoneId.of(day.timeZone()))))
                .findFirst().orElseThrow(GroupExploreService::windowChanged);
    }

    // A window already under way starts "now", which has moved on since the traveller saw it.
    private static boolean sameStart(LocalDateTime start, LocalDateTime seen, LocalDateTime localNow) {
        return start.equals(seen) || start.equals(localNow) && seen.isBefore(localNow);
    }

    private static CodedStatusException windowChanged() {
        return new CodedStatusException(HttpStatus.CONFLICT, "SHARED_WINDOW_CHANGED",
                "That free time has changed. Refresh and choose it again.");
    }

    // Null for a member whose own times could not be matched up, so no plan counts as shared.
    private static Opportunity windowAround(FreeTimeOpportunities.Schedule schedule, Instant start, Instant end) {
        return schedule.opportunities().stream()
                .filter(w -> w.earliestStart() != null && w.latestEnd() != null
                        && !w.earliestStart().isAfter(start) && !w.latestEnd().isBefore(end))
                .findFirst().orElse(null);
    }

    private static Boundary samePlan(List<Opportunity> memberWindows, Function<Opportunity, Boundary> plan) {
        var plans = memberWindows.stream().map(window -> window == null ? null : plan.apply(window)).toList();
        Boundary first = plans.getFirst();
        if (first == null || !plans.stream().allMatch(p -> p != null && p.itineraryItemId().equals(first.itineraryItemId())))
            return null;
        return first;
    }

    // Only used to pick the start point. The search itself begins there, with no travel from the earlier plan.
    private static Opportunity withPrevious(Opportunity window, Boundary previous) {
        Boundary start = previous == null || previous.flight() || !knowsWhereItEnds(previous) ? null : previous;
        return window.withBefore(start);
    }

    // A confirmed ending saved only as a place ID is still marked as needing confirmation, because it has no coordinates yet.
    private static boolean knowsWhereItEnds(Boundary plan) {
        var ending = plan.endingEvidence();
        return !plan.originRequiresConfirmation()
                || plan.coordinates() == null && ending != null && ending.confirmed() && ending.placeId() != null;
    }

    private Found result(Long tripId, ChosenWindow chosen, List<Person> people, TravellerPreferences combined,
            RecommendationContext context, ExploreResponse response) {
        var window = chosen.window();
        ZoneId zone = ZoneId.of(window.timeZone());
        // Sorted before the list is cut short, and separately so places that fully fit stay first.
        var mostWanted = Comparator.comparingLong((VisitFeasibility visit) -> interestedCount(visit.place(), people)).reversed();
        var ranked = response.withPlaces(response.feasible().stream().sorted(mostWanted).toList(),
                response.conditional().stream().sorted(mostWanted).toList());
        var found = AssistantExplore.result(ranked, AssistantExplore.window(window), null, new TreeMap<>(), false);
        var visits = Stream.concat(response.feasible().stream(), response.conditional().stream())
                .collect(Collectors.toMap(visit -> visit.place().id(), Function.identity()));
        Long destinationId = DestinationDays.covering(destinations.findByTrip_Id(tripId), window.localDate())
                .map(Destination::getId).orElse(null);
        var places = found.cards().stream()
                .map(card -> place(card, visits.get(card.place().placeId()), people, zone, destinationId))
                .toList();

        var status = ExploreStatus.FOUND;
        if (places.isEmpty())
            status = response.searchCutShort() ? ExploreStatus.SEARCH_UNFINISHED : ExploreStatus.NOTHING_FITS;
        int leftOut = response.recommendation() == null ? 0 : response.recommendation().removedByPreferences();
        var notes = notes(leftOut, chosen, combined, context);
        if (response.arrivalDeadlinePassed())
            notes.add("It's time to head to your next plan.");
        else if (response.skippedForNextPlan())
            notes.add("Couldn't finish the search because of your next plan's details. Check its time, time zone and meeting place.");
        else if (status == ExploreStatus.SEARCH_UNFINISHED)
            notes.add("Couldn't finish the search. Try again in a few minutes.");
        else if (status == ExploreStatus.NOTHING_FITS && response.placesLeftUnchecked())
            notes.add("Only the closest places were checked. A more specific activity may find others.");
        var forModel = found.places().stream()
                .map(shown -> shown.withWhyItFits(AssistantExplore.kindFit(visits.get(shown.placeId()).place(), response.recommendation())))
                .toList();
        return new Found(new Result(status, window.timeZone(), places, leftOut, notes), forModel);
    }

    private static GroupExplorePlace place(ExploreCard card, VisitFeasibility visit, List<Person> people, ZoneId zone,
            Long destinationId) {
        var shown = card.place();
        var warnings = visit.status() == VisitFeasibility.Status.CONDITIONAL
                ? visit.reasons().stream()
                        .filter(reason -> !FeasibilityEngine.INFORMATION_ONLY.contains(reason.code()))
                        // The routing error can name the travel mode, which comes from people's preferences.
                        .map(reason -> "ROUTING_PROVIDER_UNAVAILABLE".equals(reason.code()) ? "Couldn't check the route" : reason.detail())
                        .distinct().limit(MAX_WARNINGS).toList()
                : List.<String>of();
        return new GroupExplorePlace(shown.placeId(), card.name(), card.address(), card.mapsUri(), shown.travelMinutes(),
                LocalDateTime.ofInstant(shown.visitStartsAt(), zone), LocalDateTime.ofInstant(shown.visitEndsAt(), zone), destinationId,
                dietChecks(visit.place(), people), warnings, card.attributions());
    }

    private static long interestedCount(PlaceCandidate place, List<Person> people) {
        return people.stream()
                .filter(person -> !InterestSearchMap.interestsFitting(person.preferences().interests(), place).isEmpty())
                .count();
    }

    private static List<String> dietChecks(PlaceCandidate place, List<Person> people) {
        var namesByCheck = new LinkedHashMap<String, List<String>>();
        for (var person : people) {
            String check = DietRules.noteFor(person.preferences().diet(), place);
            if (check != null)
                namesByCheck.computeIfAbsent(check, key -> new ArrayList<>()).add(person.name());
        }
        return namesByCheck.entrySet().stream()
                .map(entry -> entry.getKey() + " for " + String.join(" and ", entry.getValue()))
                .toList();
    }

    // Explore's own warnings and notices are written for one traveller and can quote their limits, so none are passed on.
    private static List<String> notes(int leftOut, ChosenWindow chosen, TravellerPreferences combined, RecommendationContext context) {
        var notes = new ArrayList<String>();
        if (leftOut > 0)
            notes.add(leftOut + (leftOut == 1 ? " place" : " places") + " left out because of someone's preferences");
        if (combined.avoid() != null && !context.avoidFullyApplied())
            notes.add("Not everything people avoid could be checked for this search.");
        if (chosen.remindAboutNextPlans())
            notes.add("Leave time to get to your next plans.");
        return notes;
    }
}
