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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Works out the next fixed commitment (a booking with a place and an arrival time) that Explore must get the traveler to, resolving its
 * time zone and meeting place, and says what is still missing when it cannot.
 */
@Service
public class CommitmentResolver {
    private static final Logger LOG = LoggerFactory.getLogger(CommitmentResolver.class);
    private static final String LOOKUP_UNAVAILABLE_MESSAGE = "Couldn't look up places right now \u2014 please try again in a minute.";
    /**
     * How far a resolution got. The names are the exact words the API sends and the screen checks for, so they must not
     * be renamed.
     */
    public enum Status {
        READY, NO_FUTURE_COMMITMENT, NEEDS_SCHEDULE, NEEDS_ARRIVAL_REVIEW, NEEDS_TIMEZONE_RESOLUTION, NEEDS_TIMEZONE,
        CONTEXT_LOOKUP_REQUIRED, DESTINATION_RESOLUTION_NEEDED, DESTINATION_LOOKUP_UNAVAILABLE
    }

    /** Where a time zone came from, beyond those the schedule reader supplies. The names are sent to the screen. */
    public enum ZoneOrigin { TRAVELER_ITEM_TIMEZONE, GOOGLE_DESTINATION_TIMEZONE, UNRESOLVED }

    /** Where the meeting point came from. The names are sent to the screen. */
    public enum PointOrigin { UNRESOLVED, RESERVATION, TRAVELER_SELECTED, GOOGLE_MATCH }

    /** The rule used to decide how early the traveler must arrive. The names are sent to the screen. */
    public enum ArrivalPolicy {
        PLANNED_ACTIVITY_BOUNDARY_NOT_FIXED, USER_CONFIRMED_REQUIRED_ARRIVAL, DOCUMENTED_REQUIRED_ARRIVAL,
        FLIGHT_120_MINUTE_PLANNING_POLICY_NOT_AIRLINE_REQUIREMENT, ARRIVE_AT_SCHEDULED_START_POLICY,
        TRAVELER_SPECIFIED_ARRIVAL_MARGIN, ARRIVAL_TIME_UNRESOLVED
    }

    /** The outcome: the commitment found (if any), a status, warnings and, when the place is unclear, choices for the user. */
    public record Resolution(Commitment next, String status, List<String> warnings, List<PlaceDestination> destinationChoices) {}

    /** A time zone together with where it came from. */
    private record ZoneChoice(String zone, String source) {}

    private static final int FLIGHT_PLANNING_LEAD_MINUTES = 120;
    private static final int MAX_PLACE_LOOKUPS = 3;
    private static final double SAME_PLACE_METRES = 250;

    private final CommitmentReader reader;
    private final PlacesProvider places;
    private final Clock clock;

    /** Creates the resolver with the schedule reader and the places provider, using the real clock. */
    @Autowired
    public CommitmentResolver(CommitmentReader reader, PlacesProvider places) {
        this(reader, places, Clock.systemUTC());
    }

    /**
     * Creates the resolver with a clock of your choice. The clock only tells whether the request's own deadline for place
     * lookups has passed, which is real time and not the "as of" time of the question, so tests can set it.
     */
    CommitmentResolver(CommitmentReader reader, PlacesProvider places, Clock clock) {
        this.reader = reader;
        this.places = places;
        this.clock = clock;
    }

    /** Finds the traveler's next commitment on the trip as of the given time. */
    public Resolution resolve(Long tripId, CommitmentContext context, Instant now, Instant requestDeadline) {
        return resolveScheduled(reader.read(tripId, context.userId()), context, now, requestDeadline);
    }

    /** Resolves one chosen itinerary item as the commitment. */
    public Resolution resolveItem(Long tripId, CommitmentContext context, Long itemId, Instant departure, Instant deadline) {
        return resolveScheduled(reader.read(tripId, context.userId()).stream().filter(i -> i.id().equals(itemId)).toList(), context,
                departure, deadline);
    }

    /** Resolves the next commitment among the given scheduled items; a place lookup is allowed. */
    public Resolution resolveScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline) {
        return resolveScheduled(items, context, now, requestDeadline, true);
    }

    /**
     * A quick answer that never contacts the places provider, so the screen can show the schedule straight away instead of
     * waiting. When a place or time zone would need a lookup, the result says so rather than guessing.
     */
    public Resolution previewScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline) {
        return resolveScheduled(items, context, now, requestDeadline, false);
    }

    /**
     * Does the resolving: fills in each item's time zone from the item, the user's answers or the selection, and picks the next
     * commitment. Place lookups happen only when allowed.
     */
    private Resolution resolveScheduled(List<CommitmentReader.Scheduled> items, CommitmentContext context, Instant now,
            Instant requestDeadline, boolean lookupAllowed) {
        var scheduled = new ArrayList<>(items.stream().map(item -> item.withArrivalZone(knownZone(item, context))).toList());
        // The time zones are not all settled yet, so the order is judged by the earliest moment each item could possibly happen
        // (as if it were in the zone furthest ahead, UTC+18), minus its arrival lead. This is not a guess at any zone.
        // An item with no start has no place in that order; it goes last and is reported further on if it is ever reached.
        scheduled.sort(Comparator.comparing(item -> earliestArrival(item, context)));
        Commitment next = null;
        int lookups = 0;
        for (var item : scheduled) {
            boolean selected = isSelected(item, context);
            if (!item.hard() && !selected)
                continue;
            if (item.start() == null)
                return pending(item, Status.NEEDS_SCHEDULE, "This activity has no scheduled start.", List.of(), context);
            if (!item.start().toInstant(ZoneOffset.MIN).isAfter(now))
                continue; // Already over wherever in the world it is: the latest possible offset (UTC-18) still puts it in the past.
            if (hasBlockingArrivalIssue(item, context))
                return pending(item, Status.NEEDS_ARRIVAL_REVIEW, item.arrivalRequirementIssue(), List.of(), context);
            if (next != null
                    && !item.start().toInstant(ZoneOffset.MAX).minusSeconds(lead(item, context) * 60L).isBefore(next.requiredArrivalAt()))
                continue; // It cannot be the next one: even at its earliest it needs arriving after the one already found.
            var chosen = context.selection();
            var zone = new ZoneChoice(item.timeZone(), item.zoneSource());
            // A time zone written in the booking is always trusted; the user's answer never overrides it.
            if (!blank(zone.zone())) {
                var interpreted = interpret(item, zone.zone(), zone.source(), null, null, context);
                if (interpreted == null)
                    return pending(item, Status.NEEDS_TIMEZONE_RESOLUTION,
                            "The start time is unclear because of a daylight-saving change. Please confirm the exact time.", List.of(),
                            context);
                if (!interpreted.startsAt().isAfter(now))
                    continue;
            }
            zone = withTravelerAnswer(zone, item, context);
            Coordinates point = item.coordinates();
            PointOrigin pointOrigin = point == null ? PointOrigin.UNRESOLVED : PointOrigin.RESERVATION;
            if (selected && chosen.destination() != null) {
                point = chosen.destination();
                pointOrigin = PointOrigin.TRAVELER_SELECTED;
            }
            PlaceDestination resolved = null;
            boolean needsPlace = point == null || blank(zone.zone());
            if (selected && !blank(chosen.placeId()))
                needsPlace = true;
            if (needsPlace && !lookupAllowed)
                return pending(item, Status.CONTEXT_LOOKUP_REQUIRED,
                        "We are still looking up where this takes place. You can look at your free time in the meantime.",
                        List.of(), context);
            if (needsPlace) {
                if (++lookups > MAX_PLACE_LOOKUPS || clock.instant().isAfter(requestDeadline))
                    return pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                            "We have looked up as many places as we can for now. Please enter the meeting place and time zone yourself.",
                            List.of(), context);
                try {
                    if (selected && !blank(chosen.placeId())) {
                        // The user picked a specific place: one details call checks it, with no further text search.
                        resolved = places.destination(chosen.placeId());
                        if (!plausible(item, resolved, pointFor(item, context)))
                            return pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                                    "The place you picked does not seem to match this plan. Please pick the right meeting place.",
                                    List.of(), context);
                    } else {
                        var query = new PlacesProvider.DestinationQuery(item.placeName(), item.address(), item.locality(), point);
                        var choices = places.findDestinations(query).stream()
                                .filter(place -> plausible(item, place, pointFor(item, context))).toList();
                        if (choices.size() == 1 && strong(item, choices.getFirst(), point))
                            resolved = choices.getFirst();
                        else if (!choices.isEmpty() && point != null && blank(zone.zone()))
                            return pending(item, Status.NEEDS_TIMEZONE,
                                    "We know where to meet, but not the time zone. Please confirm the time zone.", List.of(), context);
                        else if (!choices.isEmpty())
                            return pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                                    "We could not tell exactly where to meet. Please pick the right place from the list.",
                                    choices, context);
                    }
                } catch (ProviderUnavailableException failure) {
                    // If the user already gave the place and the zone, the lookup is not needed and nothing is guessed.
                    zone = withTravelerAnswer(zone, item, context);
                    if (!blank(zone.zone())) {
                        var clarified = interpret(item, zone.zone(), zone.source(), point, pointOrigin, context);
                        if (clarified != null && !clarified.startsAt().isAfter(now))
                            continue;
                    }
                    if (point != null && blank(zone.zone()))
                        return pending(item, Status.NEEDS_TIMEZONE,
                                "We know where to meet, but could not check the time zone. Please confirm the time zone.",
                                List.of(), context);
                    if (point == null || (selected && !blank(chosen.placeId()))) {
                        // The provider's own wording is for the log only; the traveler gets a plain sentence.
                        LOG.warn("Place lookup unavailable for itinerary item {} (code {}): {}", item.id(), failure.code(),
                                failure.getMessage());
                        return pending(item, Status.DESTINATION_LOOKUP_UNAVAILABLE, LOOKUP_UNAVAILABLE_MESSAGE, List.of(), context);
                    }
                }
            }
            if (resolved != null) {
                if (point == null) {
                    point = resolved.coordinates();
                    pointOrigin = PointOrigin.GOOGLE_MATCH;
                }
                if (blank(zone.zone()) && !blank(resolved.timeZone()))
                    zone = new ZoneChoice(resolved.timeZone(), ZoneOrigin.GOOGLE_DESTINATION_TIMEZONE.name());
            }
            zone = withTravelerAnswer(zone, item, context);
            if (blank(zone.zone()))
                return pending(item, Status.NEEDS_TIMEZONE,
                        "We do not know the time zone for this plan, and we will not guess it from the rest of the trip. "
                                + "Please enter it.",
                        List.of(), context);
            var commitment = interpret(item, zone.zone(), zone.source(), point, pointOrigin, context);
            if (commitment == null)
                return pending(item, Status.NEEDS_TIMEZONE_RESOLUTION,
                        "The start time falls in a daylight-saving change, so it is unclear. Please confirm the exact time.",
                        List.of(), context);
            if (!commitment.startsAt().isAfter(now))
                continue;
            if (point == null)
                return new Resolution(commitment, Status.DESTINATION_RESOLUTION_NEEDED.name(),
                        List.of("We could not find where to meet for " + ItemWording.titleWithTime(item.title(), item.start())
                                + ". Please add the meeting place."), List.of());
            if (next == null || commitment.requiredArrivalAt().isBefore(next.requiredArrivalAt()))
                next = commitment;
        }
        return new Resolution(next, (next == null ? Status.NO_FUTURE_COMMITMENT : Status.READY).name(),
                next == null ? List.of("You have no fixed plans coming up.") : List.of(), List.of());
    }

    /**
     * Lets the user look for the actual meeting point by name. It always shows the matches, even when only one is strong,
     * because the user must still confirm the choice in a separate step.
     */
    public Resolution meetingPoints(Long tripId, Long travelerId, Long itemId, String query, Instant now) {
        if (itemId == null || query == null || query.trim().length() < 2 || query.length() > 160)
            throw new IllegalArgumentException("Enter a meeting-point name (2–160 characters).");
        var item = reader.read(tripId, travelerId).stream().filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "The selected commitment is not in this traveler's schedule. Refresh the schedule."));
        var choices = places.findDestinations(new PlacesProvider.DestinationQuery(query.trim(), null, null, item.coordinates())).stream()
                .filter(p -> p != null && !blank(p.id()) && !blank(p.name()) && p.coordinates() != null
                        && plausible(item, p, item.coordinates()))
                .toList();
        return pending(item, Status.DESTINATION_RESOLUTION_NEEDED,
                choices.isEmpty() ? "No verified meeting points matched this booking. Try the venue name and city."
                        : "Select the actual meeting point, then confirm it.",
                choices, new CommitmentContext(travelerId, null, null, Map.of()));
    }

    /** Builds a result that says the commitment cannot be used yet and what the user must clarify, with place choices if any. */
    private Resolution pending(CommitmentReader.Scheduled item, Status status, String message, List<PlaceDestination> choices,
            CommitmentContext context) {
        var zone = withTravelerAnswer(new ZoneChoice(item.timeZone(), item.zoneSource()), item, context);
        item = item.withArrivalZone(zone.zone());
        var known = blank(zone.zone()) || item.arrivalRequirementIssue() != null ? null
                : interpret(item, zone.zone(), zone.source(), pointFor(item, context), PointOrigin.UNRESOLVED, context);
        var provisional = known != null ? known
                : new Commitment(item.id(), item.title(), null, null, pointFor(item, context), zone.zone(),
                        blank(zone.source()) ? ZoneOrigin.UNRESOLVED.name() : zone.source(),
                        ArrivalPolicy.ARRIVAL_TIME_UNRESOLVED.name(), lead(item, context), PointOrigin.UNRESOLVED.name(),
                        item.start());
        String detail = ItemWording.titleWithTime(item.title(), item.start()) + ": " + message;
        return new Resolution(provisional, status.name(), List.of(detail), List.copyOf(choices));
    }

    /** The earliest moment the traveler could need to arrive for the item, or the far future when it has no start. */
    private Instant earliestArrival(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (item.start() == null)
            return Instant.MAX;
        return item.start().toInstant(ZoneOffset.MAX).minusSeconds(lead(item, context) * 60L);
    }

    /** True when the user has picked this very item (to plan around it even if it is flexible, or to set its own margin). */
    private static boolean isSelected(CommitmentReader.Scheduled item, CommitmentContext context) {
        return context.selection() != null && Objects.equals(context.selection().itineraryItemId(), item.id());
    }

    /**
     * The time zone known for an item before any lookup: the one in the booking, otherwise the one the user gave for it
     * (or, for the selected item, with the selection), otherwise nothing.
     */
    private String knownZone(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (!blank(item.timeZone()))
            return item.timeZone();
        String answered = clarification(item, context);
        return blank(answered) ? null : answered;
    }

    /** Uses the time zone the user gave for this item when none is known yet; a known zone is left as it is. */
    private ZoneChoice withTravelerAnswer(ZoneChoice zone, CommitmentReader.Scheduled item, CommitmentContext context) {
        String answered = clarification(item, context);
        if (blank(zone.zone()) && !blank(answered))
            return new ZoneChoice(answered, ZoneOrigin.TRAVELER_ITEM_TIMEZONE.name());
        return zone;
    }

    /**
     * The time zone the user gave for this specific item, either as an answer for it or with the selection when it is the
     * selected one. A trip-wide fallback zone is never used here: one zone cannot safely interpret every item's local time.
     */
    private String clarification(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (context.timeZoneClarifications() != null && !blank(context.timeZoneClarifications().get(item.id())))
            return context.timeZoneClarifications().get(item.id());
        if (!isSelected(item, context))
            return null;
        return blank(context.selection().timeZone()) ? null : context.selection().timeZone();
    }

    /**
     * True when the booking's arrival rule has a problem the user must review first. The one problem that does not block is
     * "the activity's time zone is needed": the time zone is asked for further on, so this check must not get in its way.
     */
    private boolean hasBlockingArrivalIssue(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (item.arrivalRequirementIssue() == null)
            return false;
        if (item.arrivalSource() == null)
            return true;
        var evidence = item.arrivalSource().resolve(item.start(), knownZone(item, context));
        return evidence.kind() != ConfirmedArrivalEvidence.IssueKind.TIME_ZONE_NEEDED;
    }

    /**
     * The destination point for an item: the user's chosen destination when it is the selected item, otherwise the item's own coordinates.
     */
    private Coordinates pointFor(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (isSelected(item, context) && context.selection().destination() != null)
            return context.selection().destination();
        return item.coordinates();
    }

    /**
     * Turns a scheduled item into a commitment with an exact arrival time; returns null when the item has an arrival problem or its local
     * time is ambiguous or does not exist in the zone.
     */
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
                    zoneSource, policy(item, context).name(), lead, pointOrigin == null ? null : pointOrigin.name(), item.start());
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    /** Which rule decided how early the traveler must arrive, strongest evidence first. */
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

    /** True when the user set their own arrival margin for this item and it is not shorter than the document's. */
    private boolean travelerMarginApplies(CommitmentReader.Scheduled item, CommitmentContext context) {
        if (!isSelected(item, context) || context.selection().arrivalLeadMinutes() == null)
            return false;
        Integer documented = item.documentedArrivalLeadMinutes();
        return documented == null || context.selection().arrivalLeadMinutes() >= documented;
    }

    /**
     * Minutes of lead time before the item: the larger of the user's choice and the document's figure when both exist, otherwise the
     * document's figure, otherwise 120 for a flight and 0 for anything else.
     */
    private int lead(CommitmentReader.Scheduled item, CommitmentContext context) {
        Integer documented = item.documentedArrivalLeadMinutes();
        if (isSelected(item, context) && context.selection().arrivalLeadMinutes() != null)
            return Math.max(context.selection().arrivalLeadMinutes(), documented == null ? 0 : documented);
        if (documented != null)
            return documented;
        return item.flight() ? FLIGHT_PLANNING_LEAD_MINUTES : 0;
    }

    /**
     * True when a place clearly is the item's place: within 250 metres of its point, or the same name and an exact address or locality
     * match.
     */
    private boolean strong(CommitmentReader.Scheduled item, PlaceDestination place, Coordinates point) {
        if (point != null)
            return distance(point, place.coordinates()) <= SAME_PLACE_METRES;
        return normalized(item.placeName()).equals(normalized(place.name()))
                && ((!blank(item.address()) && overlap(item.address(), place.address()) == 1)
                        || (!blank(item.locality()) && overlap(item.locality(), place.address()) == 1));
    }

    /**
     * True when a place could be the item's place. It needs an ID, name and coordinates, must be within 250 metres of the item's point (if
     * known) and match its locality. A matching venue name and locality is enough; otherwise any street numbers in the address must appear
     * and the name or address must be close enough.
     */
    private boolean plausible(CommitmentReader.Scheduled item, PlaceDestination place, Coordinates point) {
        if (place == null || blank(place.id()) || blank(place.name()) || place.coordinates() == null)
            return false;
        if (point != null && distance(point, place.coordinates()) > SAME_PLACE_METRES)
            return false;
        if (!blank(item.locality()) && overlap(item.locality(), place.address()) < 1)
            return false;
        boolean venueMatch = normalized(item.placeName()).equals(normalized(place.name()))
                || namedVenue(item.placeName(), place.name());
        // A venue's listing often leaves out the booking's entrance address or postcode, so that comparison is relaxed -- but only
        // when something independent confirms the area. That is the item's own locality (town and country) when it has one.
        // A booking without a linked destination has no locality, so its address area (the second comma-separated part)
        // is used instead of requiring the entrance postcode to appear in the venue listing.
        String[] addressParts = blank(item.address()) ? new String[0] : item.address().split(",");
        String addressArea = addressParts.length > 1 ? addressParts[1].trim() : null;
        boolean localityMatch = !blank(item.locality()) ? overlap(item.locality(), place.address()) == 1
                : !blank(addressArea) && overlap(addressArea, place.address()) == 1;
        if (venueMatch && localityMatch)
            return true;
        if (!blank(item.address())) {
            var numbers = Arrays.stream(normalized(item.address()).split(" ")).filter(token -> token.matches("[0-9]+[a-z]?")).toList();
            var actual = new HashSet<>(Arrays.asList(normalized(place.address()).split(" ")));
            if (!actual.containsAll(numbers))
                return false;
        }
        return (point != null || overlap(item.placeName(), place.name()) >= 0.5 || namedVenue(item.placeName(), place.name())
                || (!blank(item.address()) && overlap(item.address(), place.address()) >= 0.6));
    }

    /**
     * Decides whether a place may be used for a "same place as the meeting point" answer. This is stricter than an ordinary match:
     * it needs the same venue name and independent evidence of the area (a matching area in the address, or a point within 250 metres).
     */
    public static boolean matchesConfirmedMeeting(Location meeting, PlaceDestination place) {
        if (meeting == null || place == null || blank(place.id()) || place.coordinates() == null || blank(meeting.getName())
                || blank(place.name()))
            return false;
        if (!normalized(meeting.getName()).equals(normalized(place.name())) && !namedVenue(meeting.getName(), place.name()))
            return false;
        String[] parts = blank(meeting.getAddress()) ? new String[0] : meeting.getAddress().split(",");
        String area = parts.length > 1 ? parts[1].trim() : parts.length == 1 ? parts[0].trim() : null;
        if (!blank(area) && overlap(area, place.address()) < 1)
            return false;
        if (meeting.getLatitude() != null && meeting.getLongitude() != null)
            return distance(new Coordinates(meeting.getLatitude().doubleValue(), meeting.getLongitude().doubleValue()),
                    place.coordinates()) <= SAME_PLACE_METRES;
        return !blank(area) && overlap(area, place.address()) == 1;
    }

    /**
     * True when the meeting point starts with the venue's name (of at least two words), as when the entrance is added to the venue name.
     */
    private static boolean namedVenue(String meetingPoint, String venue) {
        String name = normalized(venue);
        // A meeting point may be the venue name plus an entrance, e.g. "Amber Fort Gate 2"; the area checks still apply separately.
        return name.split(" ").length >= 2 && normalized(meetingPoint).startsWith(name + " ");
    }

    /** The share of the expected text's words that also appear in the actual text. */
    private static double overlap(String expected, String actual) {
        var tokens = Arrays.stream(normalized(expected).split(" ")).filter(v -> !v.isBlank()).toList();
        var actualTokens = new HashSet<>(Arrays.asList(normalized(actual).split(" ")));
        return tokens.isEmpty() ? 0 : (double) tokens.stream().filter(actualTokens::contains).count() / tokens.size();
    }

    /** Lower-cases text and reduces it to words separated by single spaces. */
    private static String normalized(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** True when the text is null or blank. */
    private static boolean blank(String value) { return value == null || value.isBlank(); }

    /** The distance in metres between two points on the earth. */
    private static double distance(Coordinates a, Coordinates b) {
        double lat = Math.toRadians(b.latitude() - a.latitude()), lon = Math.toRadians(b.longitude() - a.longitude());
        double h = Math.pow(Math.sin(lat / 2), 2)
                + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(b.latitude())) * Math.pow(Math.sin(lon / 2), 2);
        return 6371000 * 2 * Math.asin(Math.sqrt(Math.min(1, h)));
    }
}
