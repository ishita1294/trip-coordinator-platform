package com.ishita.tripcoordinatorplatform.intelligence.commitment;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.model.Location;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import static org.springframework.util.StringUtils.hasText;

@Service
public class CommitmentResolver {
    private static final Logger LOG = LoggerFactory.getLogger(CommitmentResolver.class);
    public static final String NO_LOCATION_WARNING = "Travel to the next plan could not be checked because it has no location.";
    private static final String LOOKUP_UNAVAILABLE_MESSAGE = "Couldn't look up places right now \u2014 please try again in a minute.";
    /** These names are sent to the API and used by the screen. */
    public enum Status {
        READY, NO_FUTURE_COMMITMENT, NEEDS_SCHEDULE, NEEDS_ARRIVAL_REVIEW, NEEDS_TIMEZONE_RESOLUTION, NEEDS_TIMEZONE,
        CONTEXT_LOOKUP_REQUIRED, DESTINATION_RESOLUTION_NEEDED, DESTINATION_LOOKUP_UNAVAILABLE
    }

    public enum ZoneOrigin { TRAVELER_ITEM_TIMEZONE, GOOGLE_DESTINATION_TIMEZONE, UNRESOLVED }

    public enum PointOrigin { UNRESOLVED, RESERVATION, TRAVELER_SELECTED, GOOGLE_MATCH, SAVED_PLACE }

    public enum ArrivalPolicy {
        PLANNED_ACTIVITY_BOUNDARY_NOT_FIXED, USER_CONFIRMED_REQUIRED_ARRIVAL, DOCUMENTED_REQUIRED_ARRIVAL,
        FLIGHT_120_MINUTE_PLANNING_POLICY_NOT_AIRLINE_REQUIREMENT, ARRIVE_AT_SCHEDULED_START_POLICY,
        TRAVELER_SPECIFIED_ARRIVAL_MARGIN, ARRIVAL_TIME_UNRESOLVED
    }

    public record Resolution(Commitment next, String status, List<String> warnings, List<PlaceDestination> destinationChoices) {}

    private record ZoneChoice(String zone, String source) {}

    private static final int FLIGHT_PLANNING_LEAD_MINUTES = 120;
    private static final int MAX_PLACE_LOOKUPS = 3;
    private static final double SAME_PLACE_METRES = 250;

    private final CommitmentReader reader;
    private final PlacesProvider places;
    private final Clock clock;

    @Autowired
    public CommitmentResolver(CommitmentReader reader, PlacesProvider places) {
        this(reader, places, Clock.systemUTC());
    }

    CommitmentResolver(CommitmentReader reader, PlacesProvider places, Clock clock) {
        this.reader = reader;
        this.places = places;
        this.clock = clock;
    }

    public Resolution resolve(Long tripId, CommitmentContext context, Instant now, Instant requestDeadline) {
        return resolveScheduled(reader.read(tripId, context.userId()), context, now, requestDeadline);
    }

    public Resolution resolveItem(Long tripId, CommitmentContext context, Long itemId, Instant departure, Instant deadline) {
        return resolveScheduled(reader.read(tripId, context.userId()).stream().filter(i -> i.id().equals(itemId)).toList(), context,
                departure, deadline);
    }

    public Resolution resolveScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline) {
        return resolveScheduled(items, context, now, requestDeadline, true);
    }

    /** Does not call the places provider; asks instead of guessing. */
    public Resolution previewScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline) {
        return resolveScheduled(items, context, now, requestDeadline, false);
    }

    private Resolution resolveScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline, boolean lookupAllowed) {
        var scheduled = new ArrayList<>(items.stream().map(item -> item.withArrivalZone(knownZone(item, context))).toList());
        // Time zones are not settled, so order by the earliest moment each item could happen (as if in UTC+18).
        // Items with no start go last.
        scheduled.sort(Comparator.comparing(item -> earliestArrival(item, context)));
        var r = new Resolving(context, now, requestDeadline, lookupAllowed);
        for (var item : scheduled) {
            r.begin(item);
            var step = process(r);
            if (step.stop() != null)
                return step.stop();
            var commitment = step.commitment();
            if (commitment == null)
                continue;
            if (r.next == null || commitment.requiredArrivalAt().isBefore(r.next.requiredArrivalAt()))
                r.next = commitment;
        }
        if (r.next == null)
            return new Resolution(null, Status.NO_FUTURE_COMMITMENT.name(), List.of("You have no fixed plans coming up."), List.of());
        List<String> warnings = List.of();
        if (r.withoutLocation.contains(r.next.itineraryItemId()))
            warnings = List.of(NO_LOCATION_WARNING);
        return new Resolution(r.next, Status.READY.name(), warnings, List.of());
    }

    private record Step(boolean proceed, Resolution stop, Commitment commitment) {
        static final Step PROCEED = new Step(true, null, null);
        static final Step SKIP = new Step(false, null, null);

        static Step stop(Resolution resolution) {
            return new Step(false, resolution, null);
        }

        static Step found(Commitment commitment) {
            return new Step(false, null, commitment);
        }
    }

    private Step process(Resolving r) {
        var step = screenItem(r);
        if (step.proceed()) step = resolvePlace(r);
        if (step.proceed()) step = buildCommitment(r);
        return step;
    }

    private static final class Resolving {
        final CommitmentContext context;
        final Instant now;
        final Instant requestDeadline;
        final boolean lookupAllowed;
        Commitment next;
        final Set<Long> withoutLocation = new HashSet<>();
        int lookups;
        CommitmentReader.Scheduled item;
        boolean selected;
        CommitmentContext.Selection chosen;
        ZoneChoice zone;
        Coordinates point;
        PointOrigin pointOrigin;
        PlaceDestination resolved;
        boolean fromSavedPlace;

        Resolving(CommitmentContext context, Instant now, Instant requestDeadline, boolean lookupAllowed) {
            this.context = context;
            this.now = now;
            this.requestDeadline = requestDeadline;
            this.lookupAllowed = lookupAllowed;
        }

        void begin(CommitmentReader.Scheduled item) {
            this.item = item;
            selected = isSelected(item, context);
            chosen = context.selection();
            zone = new ZoneChoice(item.timeZone(), item.zoneSource());
            point = null;
            pointOrigin = null;
            resolved = null;
            fromSavedPlace = false;
        }
    }

    private Step screenItem(Resolving r) {
        var item = r.item;
        if (!item.hard() && !r.selected)
            return Step.SKIP;
        if (item.start() == null)
            return Step.stop(pending(item, Status.NEEDS_SCHEDULE, "This activity has no scheduled start.", List.of(), r.context));
        if (!item.start().toInstant(ZoneOffset.MIN).isAfter(r.now))
            return Step.SKIP; // Already over wherever in the world it is: the latest possible offset (UTC-18) still puts it in the past.
        if (hasBlockingArrivalIssue(item, r.context))
            return Step.stop(pending(item, Status.NEEDS_ARRIVAL_REVIEW, item.arrivalRequirementIssue(), List.of(), r.context));
        if (r.next != null && !item.start().toInstant(ZoneOffset.MAX).minusSeconds(lead(item, r.context) * 60L)
                .isBefore(r.next.requiredArrivalAt()))
            return Step.SKIP; // It cannot be the next one: even at its earliest it needs arriving after the one already found.
        // The booking's own time zone wins over the user's answer.
        if (hasText(r.zone.zone())) {
            var interpreted = interpret(item, r.zone.zone(), r.zone.source(), null, null, r.context);
            if (interpreted == null)
                return Step.stop(pending(item, Status.NEEDS_TIMEZONE_RESOLUTION,
                        "The start time is unclear because of a daylight-saving change. Please confirm the exact time.", List.of(),
                        r.context));
            if (!interpreted.startsAt().isAfter(r.now))
                return Step.SKIP;
        }
        return Step.PROCEED;
    }

    private Step resolvePlace(Resolving r) {
        var item = r.item;
        r.zone = withTravelerAnswer(r.zone, item, r.context);
        r.point = item.coordinates();
        r.pointOrigin = r.point == null ? PointOrigin.UNRESOLVED : PointOrigin.RESERVATION;
        if (r.selected && r.chosen.destination() != null) {
            r.point = r.chosen.destination();
            r.pointOrigin = PointOrigin.TRAVELER_SELECTED;
        }
        boolean needsPlace = r.point == null || !hasText(r.zone.zone());
        if (r.selected && hasText(r.chosen.placeId()))
            needsPlace = true;
        if (needsPlace && !r.lookupAllowed)
            return Step.stop(pending(item, Status.CONTEXT_LOOKUP_REQUIRED,
                    "We are still looking up where this takes place. You can look at your free time in the meantime.",
                    List.of(), r.context));
        if (!needsPlace)
            return Step.PROCEED;
        if (++r.lookups > MAX_PLACE_LOOKUPS || clock.instant().isAfter(r.requestDeadline))
            return Step.stop(pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                    "We have looked up as many places as we can for now. Please enter the meeting place and time zone yourself.",
                    List.of(), r.context));
        try {
            return findPlace(r);
        } catch (ProviderUnavailableException failure) {
            return recoverFromLookupFailure(r, failure);
        }
    }

    private Step findPlace(Resolving r) {
        var item = r.item;
        if (r.selected && hasText(r.chosen.placeId())) {
            r.resolved = places.destination(r.chosen.placeId());
            if (!plausible(item, r.resolved, pointFor(item, r.context)))
                return Step.stop(pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                        "The place you picked does not seem to match this plan. Please pick the right meeting place.",
                        List.of(), r.context));
            return Step.PROCEED;
        }
        if (r.point == null && hasText(item.googlePlaceId())) {
            r.resolved = savedPlace(item);
            r.fromSavedPlace = true;
            return Step.PROCEED;
        }
        return searchDestinations(r);
    }

    private Step searchDestinations(Resolving r) {
        var item = r.item;
        var query = new PlacesProvider.DestinationQuery(item.placeName(), item.address(), item.locality(), r.point);
        var choices = places.findDestinations(query).stream()
                .filter(place -> plausible(item, place, pointFor(item, r.context))).toList();
        if (choices.size() == 1 && strong(item, choices.getFirst(), r.point))
            r.resolved = choices.getFirst();
        else if (!choices.isEmpty() && r.point != null && !hasText(r.zone.zone()))
            return Step.stop(pending(item, Status.NEEDS_TIMEZONE,
                    "We know where to meet, but not the time zone. Please confirm the time zone.", List.of(), r.context));
        else if (!choices.isEmpty())
            return Step.stop(pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                    "We could not tell exactly where to meet. Please pick the right place from the list.",
                    choices, r.context));
        return Step.PROCEED;
    }

    private Step recoverFromLookupFailure(Resolving r, ProviderUnavailableException failure) {
        var item = r.item;
        r.zone = withTravelerAnswer(r.zone, item, r.context);
        if (hasText(r.zone.zone())) {
            var clarified = interpret(item, r.zone.zone(), r.zone.source(), r.point, r.pointOrigin, r.context);
            if (clarified != null && !clarified.startsAt().isAfter(r.now))
                return Step.SKIP;
        }
        if (r.point != null && !hasText(r.zone.zone()))
            return Step.stop(pending(item, Status.NEEDS_TIMEZONE,
                    "We know where to meet, but could not check the time zone. Please confirm the time zone.",
                    List.of(), r.context));
        if (r.point == null || (r.selected && hasText(r.chosen.placeId()))) {
            // The provider's wording is for the log only.
            LOG.warn("Place lookup unavailable for itinerary item {} (code {}): {}", item.id(), failure.code(),
                    failure.getMessage());
            return Step.stop(pending(item, Status.DESTINATION_LOOKUP_UNAVAILABLE, LOOKUP_UNAVAILABLE_MESSAGE, List.of(),
                    r.context));
        }
        return Step.PROCEED;
    }

    private Step buildCommitment(Resolving r) {
        var item = r.item;
        useResolvedPlace(r);
        r.zone = withTravelerAnswer(r.zone, item, r.context);
        if (!hasText(r.zone.zone()))
            return Step.stop(pending(item, Status.NEEDS_TIMEZONE,
                    "We do not know the time zone for this plan, and we will not guess it from the rest of the trip. "
                            + "Please enter it.",
                    List.of(), r.context));
        var commitment = interpret(item, r.zone.zone(), r.zone.source(), r.point, r.pointOrigin, r.context);
        if (commitment == null)
            return Step.stop(pending(item, Status.NEEDS_TIMEZONE_RESOLUTION,
                    "The start time falls in a daylight-saving change, so it is unclear. Please confirm the exact time.",
                    List.of(), r.context));
        // Shown on screen only. The city shows only for a meeting place the traveller confirmed.
        commitment = commitment.withMeetingPlace(r.resolved != null ? r.resolved.name() : item.placeName(),
                r.resolved != null && r.fromSavedPlace ? r.resolved.city() : null);
        if (!commitment.startsAt().isAfter(r.now))
            return Step.SKIP;
        if (r.point == null && hasNoPlace(item)) {
            r.withoutLocation.add(item.id());
            return Step.found(commitment);
        }
        if (r.point == null)
            return Step.stop(new Resolution(commitment, Status.DESTINATION_RESOLUTION_NEEDED.name(),
                    List.of("We could not find where to meet for " + ItemWording.titleWithTime(item.title(), item.start())
                            + ". Please add the meeting place."), List.of()));
        return Step.found(commitment);
    }

    private static void useResolvedPlace(Resolving r) {
        if (r.resolved == null) return;
        if (r.point == null) {
            r.point = r.resolved.coordinates();
            r.pointOrigin = r.fromSavedPlace ? PointOrigin.SAVED_PLACE : PointOrigin.GOOGLE_MATCH;
        }
        if (!hasText(r.zone.zone()) && hasText(r.resolved.timeZone()))
            r.zone = new ZoneChoice(r.resolved.timeZone(), ZoneOrigin.GOOGLE_DESTINATION_TIMEZONE.name());
    }

    private PlaceDestination savedPlace(CommitmentReader.Scheduled item) {
        var place = places.destination(item.googlePlaceId());
        if (!PlaceDestination.isVerified(place, item.googlePlaceId()))
            throw new ProviderUnavailableException("The saved place for this activity could not be verified.");
        return place;
    }

    /** Shows every match, even one strong one; the user confirms separately. */
    public Resolution meetingPoints(Long tripId, Long travelerId, Long itemId, String query, Instant now) {
        if (itemId == null || query == null || query.trim().length() < 2 || query.length() > 160)
            throw new IllegalArgumentException("Enter a meeting-point name (2–160 characters).");
        var item = reader.read(tripId, travelerId).stream().filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "The selected commitment is not in this traveler's schedule. Refresh the schedule."));
        var choices = places.findDestinations(new PlacesProvider.DestinationQuery(query.trim(), null, null, item.coordinates())).stream()
                .filter(p -> p != null && hasText(p.id()) && hasText(p.name()) && p.coordinates() != null
                        && plausible(item, p, item.coordinates()))
                .toList();
        return pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                choices.isEmpty() ? "No verified meeting points matched this booking. Try the venue name and city."
                        : "Select the actual meeting point, then confirm it.",
                choices, new CommitmentContext(travelerId, null, null, Map.of()));
    }

    private Resolution pending(CommitmentReader.Scheduled item, Status status, String message, List<PlaceDestination> choices,
            CommitmentContext context) {
        var zone = withTravelerAnswer(new ZoneChoice(item.timeZone(), item.zoneSource()), item, context);
        item = item.withArrivalZone(zone.zone());
        var known = !hasText(zone.zone()) || item.arrivalRequirementIssue() != null ? null
                : interpret(item, zone.zone(), zone.source(), pointFor(item, context), PointOrigin.UNRESOLVED, context);
        var provisional = known != null ? known
                : new Commitment(item.id(), item.title(), null, null, pointFor(item, context), zone.zone(),
                        !hasText(zone.source()) ? ZoneOrigin.UNRESOLVED.name() : zone.source(),
                        ArrivalPolicy.ARRIVAL_TIME_UNRESOLVED.name(), lead(item, context), PointOrigin.UNRESOLVED.name(), item.start(),
                        null, null);
        String detail = ItemWording.titleWithTime(item.title(), item.start()) + ": " + message;
        return new Resolution(provisional, status.name(), List.of(detail), List.copyOf(choices));
    }

    private Instant earliestArrival(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (item.start() == null)
            return Instant.MAX;
        return item.start().toInstant(ZoneOffset.MAX).minusSeconds(lead(item, context) * 60L);
    }

    private static boolean hasNoPlace(CommitmentReader.Scheduled item) {
        return item.reservationId() == null && !hasText(item.placeName()) && !hasText(item.address())
                && !hasText(item.googlePlaceId());
    }

    private static boolean isSelected(CommitmentReader.Scheduled item, CommitmentContext context) {
        return context.selection() != null && Objects.equals(context.selection().itineraryItemId(), item.id());
    }

    private String knownZone(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (hasText(item.timeZone()))
            return item.timeZone();
        String answered = clarification(item, context);
        return !hasText(answered) ? null : answered;
    }

    private ZoneChoice withTravelerAnswer(ZoneChoice zone, CommitmentReader.Scheduled item, CommitmentContext context) {
        String answered = clarification(item, context);
        if (!hasText(zone.zone()) && hasText(answered))
            return new ZoneChoice(answered, ZoneOrigin.TRAVELER_ITEM_TIMEZONE.name());
        return zone;
    }

    /** No trip-wide fallback zone: one zone cannot interpret every item's local time. */
    private String clarification(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (context.timeZoneClarifications() != null && hasText(context.timeZoneClarifications().get(item.id())))
            return context.timeZoneClarifications().get(item.id());
        if (!isSelected(item, context))
            return null;
        return !hasText(context.selection().timeZone()) ? null : context.selection().timeZone();
    }

    /** A missing time zone does not block here; it is asked for later. */
    private boolean hasBlockingArrivalIssue(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (item.arrivalRequirementIssue() == null)
            return false;
        if (item.arrivalSource() == null)
            return true;
        var evidence = item.arrivalSource().resolve(item.start(), knownZone(item, context));
        return evidence.kind() != ConfirmedArrivalEvidence.IssueKind.TIME_ZONE_NEEDED;
    }

    private Coordinates pointFor(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (isSelected(item, context) && context.selection().destination() != null)
            return context.selection().destination();
        return item.coordinates();
    }

    private Commitment interpret(CommitmentReader.Scheduled item, String zoneText, String zoneSource, Coordinates point,
            PointOrigin pointOrigin, CommitmentContext context) {
        item = item.withArrivalZone(zoneText);
        if (item.start() == null || item.arrivalRequirementIssue() != null)
            return null;
        try {
            var offsets = ZoneId.of(zoneText).getRules().getValidOffsets(item.start());
            if (offsets.size() != 1)
                return null;
            Instant start = item.start().toInstant(offsets.getFirst());
            int lead = lead(item, context);
            return new Commitment(item.id(), item.title(), start, start.minusSeconds(lead * 60L), point, ZoneId.of(zoneText).getId(),
                    zoneSource, policy(item, context).name(), lead, pointOrigin == null ? null : pointOrigin.name(), item.start(), null,
                    null);
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private ArrivalPolicy policy(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (!item.hard())
            return ArrivalPolicy.PLANNED_ACTIVITY_BOUNDARY_NOT_FIXED;
        if (travelerMarginApplies(item, context))
            return ArrivalPolicy.TRAVELER_SPECIFIED_ARRIVAL_MARGIN;
        if (item.arrivalSource() != null && item.arrivalSource().reviewedArrivalAt() != null)
            return ArrivalPolicy.USER_CONFIRMED_REQUIRED_ARRIVAL;
        if (item.documentedArrivalLeadMinutes() != null)
            return ArrivalPolicy.DOCUMENTED_REQUIRED_ARRIVAL;
        if (item.flight())
            return ArrivalPolicy.FLIGHT_120_MINUTE_PLANNING_POLICY_NOT_AIRLINE_REQUIREMENT;
        return ArrivalPolicy.ARRIVE_AT_SCHEDULED_START_POLICY;
    }

    private boolean travelerMarginApplies(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (!isSelected(item, context) || context.selection().arrivalLeadMinutes() == null)
            return false;
        Integer documented = item.documentedArrivalLeadMinutes();
        return documented == null || context.selection().arrivalLeadMinutes() >= documented;
    }

    /** The larger of the user's and the document's lead; default 120 for a flight, else 0. */
    private int lead(CommitmentReader.Scheduled item, CommitmentContext context) {
        Integer documented = item.documentedArrivalLeadMinutes();
        if (isSelected(item, context) && context.selection().arrivalLeadMinutes() != null)
            return Math.max(context.selection().arrivalLeadMinutes(), documented == null ? 0 : documented);
        if (documented != null)
            return documented;
        return item.flight() ? FLIGHT_PLANNING_LEAD_MINUTES : 0;
    }

    /** Within 250 m, or the same name with an exact address or locality match. */
    private boolean strong(CommitmentReader.Scheduled item, PlaceDestination place, Coordinates point) {
        if (point != null)
            return point.distanceMetersTo(place.coordinates()) <= SAME_PLACE_METRES;
        return normalized(item.placeName()).equals(normalized(place.name()))
                && ((hasText(item.address()) && overlap(item.address(), place.address()) == 1)
                        || (hasText(item.locality()) && overlap(item.locality(), place.address()) == 1));
    }

    /** Needs ID, name, coordinates and a locality match, within 250 m if known, plus a name or address match. */
    private boolean plausible(CommitmentReader.Scheduled item, PlaceDestination place, Coordinates point) {
        if (place == null || !hasText(place.id()) || !hasText(place.name()) || place.coordinates() == null)
            return false;
        if (point != null && point.distanceMetersTo(place.coordinates()) > SAME_PLACE_METRES)
            return false;
        if (hasText(item.locality()) && overlap(item.locality(), place.address()) < 1)
            return false;
        // A plan typed by hand has only its title to compare a picked place with.
        String name = item.placeName() != null ? item.placeName() : item.title();
        boolean venueMatch = normalized(name).equals(normalized(place.name())) || namedVenue(name, place.name());
        // A venue listing often omits the entrance address or postcode, so this is relaxed only when the item's locality
        // (or its address area) independently confirms the area.
        String[] addressParts = !hasText(item.address()) ? new String[0] : item.address().split(",");
        String addressArea = addressParts.length > 1 ? addressParts[1].trim() : null;
        boolean localityMatch = hasText(item.locality()) ? overlap(item.locality(), place.address()) == 1
                : hasText(addressArea) && overlap(addressArea, place.address()) == 1;
        if (venueMatch && localityMatch)
            return true;
        if (hasText(item.address())) {
            var numbers = Arrays.stream(normalized(item.address()).split(" ")).filter(token -> token.matches("[0-9]+[a-z]?")).toList();
            var actual = new HashSet<>(Arrays.asList(normalized(place.address()).split(" ")));
            if (!actual.containsAll(numbers))
                return false;
        }
        return (point != null || overlap(name, place.name()) >= 0.5 || namedVenue(name, place.name())
                || (hasText(item.address()) && overlap(item.address(), place.address()) >= 0.6));
    }

    /** Stricter: the same venue name plus independent evidence of the area. */
    public static boolean matchesConfirmedMeeting(Location meeting, PlaceDestination place) {
        if (meeting == null || place == null || !hasText(place.id()) || place.coordinates() == null || !hasText(meeting.getName())
                || !hasText(place.name()))
            return false;
        if (!normalized(meeting.getName()).equals(normalized(place.name())) && !namedVenue(meeting.getName(), place.name()))
            return false;
        String[] parts = !hasText(meeting.getAddress()) ? new String[0] : meeting.getAddress().split(",");
        String area = parts.length > 1 ? parts[1].trim() : parts.length == 1 ? parts[0].trim() : null;
        if (hasText(area) && overlap(area, place.address()) < 1)
            return false;
        if (meeting.getLatitude() != null && meeting.getLongitude() != null)
            return new Coordinates(meeting.getLatitude().doubleValue(), meeting.getLongitude().doubleValue())
                    .distanceMetersTo(place.coordinates()) <= SAME_PLACE_METRES;
        return hasText(area) && overlap(area, place.address()) == 1;
    }

    private static boolean namedVenue(String meetingPoint, String venue) {
        String name = normalized(venue);
        // e.g. "Amber Fort Gate 2": the venue name plus an entrance.
        return name.split(" ").length >= 2 && normalized(meetingPoint).startsWith(name + " ");
    }

    private static double overlap(String expected, String actual) {
        var tokens = Arrays.stream(normalized(expected).split(" ")).filter(v -> !v.isBlank()).toList();
        var actualTokens = new HashSet<>(Arrays.asList(normalized(actual).split(" ")));
        return tokens.isEmpty() ? 0 : (double) tokens.stream().filter(actualTokens::contains).count() / tokens.size();
    }

    private static String normalized(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
