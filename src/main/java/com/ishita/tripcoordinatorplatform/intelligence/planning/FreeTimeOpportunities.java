package com.ishita.tripcoordinatorplatform.intelligence.planning;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.ItemWording;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.util.Hashes;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Derived participant schedule, not an itinerary write or cached provider response. */
@Service
public class FreeTimeOpportunities {
    public record Boundary(Long itineraryItemId, String title, LocalDateTime localStart, LocalDateTime localEnd,
            Instant start, Instant end, String timeZone, String timezoneSource, Coordinates coordinates, boolean flight, boolean hard,
            boolean originRequiresConfirmation, String locationName, CommitmentReader.EndingEvidence endingEvidence) {
        public static Boundary of(Long itineraryItemId, String title, LocalDateTime localStart, LocalDateTime localEnd, Instant start,
                Instant end, String timeZone, String timezoneSource, Coordinates coordinates, boolean flight) {
            return new Boundary(itineraryItemId, title, localStart, localEnd, start, end, timeZone, timezoneSource, coordinates, flight,
                    true, false, title, null);
        }
    }

    public record Opportunity(String id, LocalDate localDate, String timeZone, Instant earliestStart,
            Instant latestEnd, Long calendarMinutes, Boundary before, Boundary after,
            Coordinates suggestedOrigin, String status, LocalDateTime localEarliestStart,
            LocalDateTime localLatestEnd, String originBoundary, boolean overnight,
            @JsonInclude(JsonInclude.Include.ALWAYS)
            Boundary constrainingCommitment,
            @JsonIgnore List<Reason> notes) {
        /** Codes screens use instead of reading the reason wording. */
        public static final String RESOLVE_TIMEZONE = "RESOLVE_TIMEZONE";
        public static final String REST_TIME = "REST_TIME";
        public static final String UNASSIGNED_PLAN = "UNASSIGNED_PLAN";

        /** One sentence about the window; code is set only if other code checks for it. */
        public record Reason(String code, String text) {
            static Reason plain(String text) {
                return new Reason(null, text);
            }
        }

        public Opportunity(String id, LocalDate localDate, String timeZone, Instant earliestStart, Instant latestEnd, Long calendarMinutes,
                Boundary before, Boundary after, Coordinates suggestedOrigin, String status, List<String> reasons,
                LocalDateTime localEarliestStart, LocalDateTime localLatestEnd, String originBoundary, boolean overnight,
                Boundary constrainingCommitment) {
            this(id, localDate, timeZone, earliestStart, latestEnd, calendarMinutes, before, after, suggestedOrigin, status,
                    localEarliestStart, localLatestEnd, originBoundary, overnight, constrainingCommitment,
                    reasons.stream().map(Reason::plain).toList());
        }

        @JsonProperty("reasons")
        public List<String> reasons() {
            return notes.stream().map(Reason::text).toList();
        }

        @JsonProperty("reasonsByCode")
        public Map<String, String> reasonsByCode() {
            var byCode = new LinkedHashMap<String, String>();
            notes.stream().filter(note -> note.code() != null).forEach(note -> byCode.put(note.code(), note.text()));
            return byCode;
        }

        public Opportunity withBefore(Boundary newBefore) {
            return new Opportunity(id, localDate, timeZone, earliestStart, latestEnd, calendarMinutes, newBefore, after, suggestedOrigin,
                    status, localEarliestStart, localLatestEnd, originBoundary, overnight, constrainingCommitment, notes);
        }

        Opportunity withStatus(String newStatus) {
            return new Opportunity(id, localDate, timeZone, earliestStart, latestEnd, calendarMinutes, before, after, suggestedOrigin,
                    newStatus, localEarliestStart, localLatestEnd, originBoundary, overnight, constrainingCommitment, notes);
        }

        Opportunity withoutWindowEnd() {
            return new Opportunity(id, localDate, timeZone, earliestStart, null, null, before, after, suggestedOrigin, status,
                    localEarliestStart, localLatestEnd, originBoundary, overnight, constrainingCommitment, notes);
        }

        Opportunity withNote(Reason extra) {
            var all = new ArrayList<>(notes);
            all.add(extra);
            return new Opportunity(id, localDate, timeZone, earliestStart, latestEnd, calendarMinutes, before, after, suggestedOrigin,
                    status, localEarliestStart, localLatestEnd, originBoundary, overnight, constrainingCommitment, List.copyOf(all));
        }
    }

    public record Schedule(Long tripId, Long userId, LocalDate tripStart, LocalDate tripEnd, String revision,
            Instant assessedAt, List<Opportunity> opportunities, List<String> warnings, ExplorationHours hours, long hoursVersion) {
    }

    public record Snapshot(Schedule schedule, List<CommitmentReader.Scheduled> commitments, Map<Long, String> clarifications) {

        public List<CommitmentReader.Scheduled> commitmentsWithId(Long itemId) {
            return commitments.stream().filter(item -> item.id().equals(itemId)).toList();
        }
    }

    public record Selection(String id, String revision, Map<Long, Instant> completedAt, Map<Long, Instant> expectedEnds) {

        public Selection {
            completedAt = completedAt == null ? Map.of() : Map.copyOf(completedAt);
            expectedEnds = expectedEnds == null ? Map.of() : Map.copyOf(expectedEnds);
        }
    }

    private final CommitmentReader reader;

    public FreeTimeOpportunities(CommitmentReader reader) { this.reader = reader; }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Schedule read(Long tripId, Long userId, Map<Long, String> clarifications, Instant now) {
        return read(tripId, userId, clarifications, Map.of(), now);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Schedule read(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt, Instant now) {
        return snapshot(tripId, userId, clarifications, completedAt, now).schedule();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Schedule read(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt,
            Map<Long, Instant> expectedEnds, Instant now) {
        return snapshot(tripId, userId, clarifications, completedAt, expectedEnds, now).schedule();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Snapshot snapshot(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt, Instant now) {
        return snapshot(tripId, userId, clarifications, completedAt, Map.of(), now);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Snapshot snapshot(Long tripId, Long userId, Map<Long, String> clarifications, Map<Long, Instant> completedAt,
            Map<Long, Instant> expectedEnds, Instant now) {
        // Suspend ambient transactions so final revalidation cannot inherit an older snapshot.
        var source = reader.snapshot(tripId, userId); // One statement includes membership and both participant sets.
        var assigned = source.assigned();
        var unassigned = source.unassigned().stream()
                .filter(i -> i.end() == null || i.end().toInstant(ZoneOffset.MIN).isAfter(now)).toList();
        var schedule = derive(tripId, userId, source.tripStart(), source.tripEnd(), assigned, clarifications, completedAt, expectedEnds,
                now, ExplorationHoursStore.decode(source.explorationHours()), source.hoursVersion());
        return withUnassigned(schedule, assigned, unassigned, clarifications, now);
    }

    private static Snapshot withUnassigned(Schedule schedule, List<CommitmentReader.Scheduled> assigned,
            List<CommitmentReader.Unassigned> unassigned, Map<Long, String> clarifications, Instant now) {
        if (unassigned.isEmpty())
            return new Snapshot(schedule, assigned, clarifications);
        return new Snapshot(new Schedule(schedule.tripId(), schedule.userId(), schedule.tripStart(), schedule.tripEnd(),
                revision(schedule.revision() + unassigned), now,
                schedule.opportunities().stream().map(o -> {
                    var relevant = unassigned.stream().filter(i -> mayOverlap(i, o)).toList();
                    return relevant.isEmpty() ? o
                            : o.withStatus("CLARIFICATION_REQUIRED")
                                    .withNote(new Opportunity.Reason(Opportunity.UNASSIGNED_PLAN,
                                            overlapReason(relevant)));
                }).toList(),
                appendAll(schedule.warnings(), unassignedWarnings(unassigned)),
                schedule.hours(), schedule.hoursVersion()), assigned, clarifications);
    }

    private static boolean mayOverlap(CommitmentReader.Unassigned item, Opportunity window) {
        if (item.start() == null)
            return true;
        if (window.earliestStart() == null || window.latestEnd() == null) {
            LocalDate firstDay = item.start().toLocalDate();
            LocalDate lastDay = item.end() == null ? firstDay : item.end().toLocalDate();
            return !firstDay.isAfter(window.localLatestEnd().toLocalDate()) && !lastDay.isBefore(window.localDate());
        }
        // The item has no zone, so it is compared at the widest offsets it could have.
        return item.start().toInstant(ZoneOffset.MAX).isBefore(window.latestEnd())
                && (item.end() == null || item.end().toInstant(ZoneOffset.MIN).isAfter(window.earliestStart()));
    }

    public static Schedule derive(Long tripId, Long userId, LocalDate tripStart, LocalDate tripEnd, List<CommitmentReader.Scheduled> facts,
            Map<Long, String> clarifications, Map<Long, Instant> completedAt, Map<Long, Instant> expectedEnds, Instant now,
            ExplorationHours hours, long hoursVersion) {
        if (expectedEnds == null)
            expectedEnds = Map.of();
        if (expectedEnds.size() > 100 || !facts.stream().map(CommitmentReader.Scheduled::id).collect(Collectors.toSet())
                .containsAll(expectedEnds.keySet()))
            throw new IllegalArgumentException("Expected ends must belong to this traveler's commitments.");
        if (clarifications == null || clarifications.size() > 100
                || clarifications.values().stream().anyMatch(z -> z == null || !ZoneId.getAvailableZoneIds().contains(z)))
            throw new IllegalArgumentException("Use item-specific IANA timezones.");
        facts = facts.stream()
                .map(i -> i.withArrivalZone(i.timeZone() == null || i.timeZone().isBlank() ? clarifications.get(i.id()) : i.timeZone()))
                .toList();
        if (completedAt == null)
            completedAt = Map.of();
        if (completedAt.size() > 100)
            throw new IllegalArgumentException("Too many completion clarifications.");
        String revision = revision(tripId + ":" + userId + ":" + tripStart + ":" + tripEnd + ":"
                + facts.stream().sorted(Comparator.comparing(CommitmentReader.Scheduled::id)).toList() + ":" + new TreeMap<>(clarifications)
                + ":" + new TreeMap<>(completedAt) + ":" + new TreeMap<>(expectedEnds) + ":" + hours + ":" + hoursVersion);
        List<String> warnings = new ArrayList<>();
        List<Boundary> known = knownBoundaries(facts, clarifications, completedAt, expectedEnds, now, warnings);
        Map<Long, Integer> leads = new HashMap<>();
        facts.forEach(
                i -> leads.put(i.id(), i.documentedArrivalLeadMinutes() != null ? i.documentedArrivalLeadMinutes() : i.flight() ? 120 : 0));
        checkExpectedEnds(known, leads, expectedEnds);
        var daily = daily(tripId, userId, tripStart, tripEnd, revision, known, leads, expectedEnds.keySet(), now, hours, hoursVersion,
                warnings);
        return withArrivalIssues(daily, facts);
    }

    private static List<Boundary> knownBoundaries(List<CommitmentReader.Scheduled> facts, Map<Long, String> clarifications,
            Map<Long, Instant> completedAt, Map<Long, Instant> expectedEnds, Instant now, List<String> warnings) {
        List<Boundary> known = new ArrayList<>();
        for (var item : facts) {
            String zone = item.timeZone() == null || item.timeZone().isBlank() ? clarifications.get(item.id()) : item.timeZone();
            Instant start = strict(item.start(), zone);
            String endZone = item.endTimeZone() == null ? zone : item.endTimeZone();
            Instant end = strict(item.end(), endZone);
            var completed = completedAt.get(item.id());
            if (completed != null) {
                if (start == null || completed.isBefore(start) || completed.isAfter(now))
                    throw new IllegalArgumentException(
                            "A completion confirmation must follow the resolved start and cannot be in the future.");
                end = completed;
            }
            var expected = expectedEnds.get(item.id());
            if (expected != null) {
                if (item.end() != null || completed != null || start == null || !expected.isAfter(start))
                    throw new IllegalArgumentException("Estimate only a missing end, after the commitment's resolved start.");
                end = expected;
            }
            // Only discard unresolved historical data when past in every legal UTC offset.
            if (start == null && item.start() != null && !item.start().toInstant(ZoneOffset.MIN).isAfter(now)
                    && item.end() != null && !item.end().toInstant(ZoneOffset.MIN).isAfter(now))
                continue;
            if (item.start() == null) {
                warnings.add(ItemWording.titleWithTime(item.title(), null)
                        + " has no scheduled start and cannot establish a calendar window.");
                continue;
            }
            if (end != null && start != null && !end.isAfter(start)) {
                end = null;
                warnings.add("The end of " + ItemWording.titleWithTime(item.title(), item.start())
                        + " is not after its start, so its end is treated as unknown.");
            }
            known.add(new Boundary(item.id(), item.title(), item.start(),
                    end == null ? item.end() : LocalDateTime.ofInstant(end, ZoneId.of(endZone)), start, end, zone,
                    zone == null ? "UNRESOLVED" : item.timeZone() == null ? "TRAVELER_ITEM_TIMEZONE" : item.zoneSource(),
                    item.coordinates(), item.flight(), item.hard(), item.reservationId() != null, item.placeName(), item.endingEvidence()));
        }
        return known;
    }

    private static void checkExpectedEnds(List<Boundary> known, Map<Long, Integer> leads, Map<Long, Instant> expectedEnds) {
        // Validate estimates even when the day timezone is unresolved.
        for (var item : known)
            if (expectedEnds.containsKey(item.itineraryItemId())) {
                var next = known.stream().filter(n -> n.start() != null && item.start() != null && n.start().isAfter(item.start()))
                        .min(Comparator.comparing(Boundary::start)).orElse(null);
                if (next != null && item.end().isAfter(requiredArrival(next, leads)))
                    throw new IllegalArgumentException("Expected end overlaps the next commitment's required arrival.");
            }
    }

    private static Schedule withArrivalIssues(Schedule daily, List<CommitmentReader.Scheduled> facts) {
        var arrivalIssues = new HashMap<Long, String>();
        facts.forEach(i -> {
            if (i.arrivalRequirementIssue() != null)
                arrivalIssues.put(i.id(), i.arrivalRequirementIssue());
        });
        if (arrivalIssues.isEmpty())
            return daily;
        return new Schedule(daily.tripId(), daily.userId(), daily.tripStart(), daily.tripEnd(), daily.revision(), daily.assessedAt(),
                daily.opportunities().stream().map(o -> {
            String issue = o.constrainingCommitment() == null ? null : arrivalIssues.get(o.constrainingCommitment().itineraryItemId());
            return issue == null ? o
                    : o.withoutWindowEnd().withStatus("CLARIFICATION_REQUIRED").withNote(Opportunity.Reason.plain(issue));
        }).toList(), daily.warnings(), daily.hours(), daily.hoursVersion());
    }

    private static Instant requiredArrival(Boundary boundary, Map<Long, Integer> leads) {
        return boundary.start().minusSeconds(leads.get(boundary.itineraryItemId()) * 60L);
    }

    private static final class DayBuild {
        final List<Boundary> items;
        final Map<Long, Integer> leads;
        final Set<Long> estimated;
        final Instant now;
        final ExplorationHours hours;
        final List<Boundary> ordered;
        final List<Opportunity> results = new ArrayList<>();
        final Set<String> ids = new HashSet<>();
        final Map<LocalDate, List<Boundary>> zonelessByDay = new HashMap<>();
        final Set<LocalDate> placeholderDays = new HashSet<>();
        Instant coveredUntil;

        DayBuild(List<Boundary> items, Map<Long, Integer> leads, Set<Long> estimated, Instant now, ExplorationHours hours) {
            this.items = items;
            this.leads = leads;
            this.estimated = estimated;
            this.now = now;
            this.hours = hours;
            this.ordered = items.stream().filter(b -> b.start() != null)
                    .sorted(Comparator.comparing((Boundary b) -> requiredArrival(b, leads)).thenComparing(Boundary::itineraryItemId))
                    .toList();
        }
    }

    private static Schedule daily(Long tripId, Long userId, LocalDate tripStart, LocalDate tripEnd, String revision, List<Boundary> items,
            Map<Long, Integer> leads, Set<Long> estimated, Instant now, ExplorationHours hours, long version, List<String> warnings) {
        var b = new DayBuild(items, leads, estimated, now, hours);
        for (LocalDate date = tripStart; !date.isAfter(tripEnd); date = date.plusDays(1)) {
            var day = hours.day(date);
            String zone = zoneForDay(b, date, day);
            LocalDateTime localStart = date.atTime(day.dayStart()), localEnd = date.plusDays(day.endDayOffset()).atTime(day.dayEnd());
            Instant start = strict(localStart, zone), end = strict(localEnd, zone);
            if (start == null || end == null) {
                addUnresolvedDay(b, date, day, zone, localStart, localEnd);
                continue;
            }
            if (!end.isAfter(start))
                throw new IllegalArgumentException("Day end must follow day start.");
            if (b.coveredUntil != null && start.isBefore(b.coveredUntil))
                start = b.coveredUntil;
            if (b.coveredUntil == null || end.isAfter(b.coveredUntil))
                b.coveredUntil = end;
            if (!start.isBefore(end))
                continue;
            addZonelessEntry(b, date, day, zone, localStart, localEnd, end);
            addWindowsAroundItems(b, date, zone, start, end);
        }
        return new Schedule(tripId, userId, tripStart, tripEnd, revision, now, askAboutZonelessItems(b), List.copyOf(warnings), hours,
                version);
    }

    private static String zoneForDay(DayBuild b, LocalDate date, ExplorationHours.Day day) {
        String zone = day.timeZone() != null ? day.timeZone() : b.hours.timeZone();
        if (zone == null) {
            var zones = b.items.stream().filter(i -> i.localStart().toLocalDate().equals(date)).map(Boundary::timeZone)
                    .filter(Objects::nonNull).distinct().toList();
            if (zones.isEmpty())
                zones = b.items.stream().map(Boundary::timeZone).filter(Objects::nonNull).distinct().toList();
            if (zones.size() == 1)
                zone = zones.getFirst();
        }
        return zone;
    }

    private static void addUnresolvedDay(DayBuild b, LocalDate date, ExplorationHours.Day day, String zone, LocalDateTime localStart,
            LocalDateTime localEnd) {
        if (localEnd.toInstant(ZoneOffset.MIN).isAfter(b.now)) {
            if (zone == null)
                calendarOnlyDay(b.results, b.ids, localStart, localEnd, b.items, b.leads,
                        "Choose this day's timezone and resolve activity timezones before route evaluation.");
            else
                b.results.add(new Opportunity("day-" + date, date, zone, null, null, null, null, null, null, "CALENDAR_NEEDS_TIMEZONE",
                        List.of("Exploration hours fall in an ambiguous or nonexistent local time. Adjust this day's hours."),
                        localStart, localEnd, "DAY_START", day.endDayOffset() == 1, null));
        }
    }

    private static void addZonelessEntry(DayBuild b, LocalDate date, ExplorationHours.Day day, String zone, LocalDateTime localStart,
            LocalDateTime localEnd, Instant end) {
        // An item with no zone is compared by local clock times, so one evening's dinner never reaches the next morning.
        var unresolved = b.items.stream().filter(i -> i.start() == null && touchesLocalDay(i, b.leads.get(i.itineraryItemId()),
                localStart, localEnd)).toList();
        if (unresolved.isEmpty())
            return;
        String resolveSentence = "Resolve the timezone of "
                + unresolved.stream().map(Boundary::title).toList() + " before verifying this day.";
        if (end.isAfter(b.now))
            b.placeholderDays.add(date);
        if (end.isAfter(b.now))
            b.results.add(new Opportunity("day-" + date, date, zone, null, end, null, unresolved.getFirst(), null, null,
                    "CALENDAR_NEEDS_TIMEZONE", localStart, localEnd, "DAY_START", day.endDayOffset() == 1, null,
                    List.of(new Opportunity.Reason(Opportunity.RESOLVE_TIMEZONE, resolveSentence))));
        // One item without a zone must not hide the rest.
        b.zonelessByDay.put(date, unresolved);
    }

    private record DayFrame(LocalDate date, String zone, Instant end) {}

    private record Axis<T extends Comparable<? super T>>(Function<Boundary, T> start, Function<Boundary, T> end,
            Function<Boundary, T> deadline) {}

    private interface WindowSink<T> {
        void add(T from, T to, Boundary before, Boundary after, boolean unknown);
    }

    private static void addWindowsAroundItems(DayBuild b, LocalDate date, String zone, Instant start, Instant end) {
        var day = new DayFrame(date, zone, end);
        var axis = new Axis<Instant>(Boundary::start, Boundary::end, next -> requiredArrival(next, b.leads));
        walkWindows(b.ordered, start, end, axis, (from, to, before, after, unknown) -> addDaily(b, day, from, to, before, after, unknown));
    }

    private static <T extends Comparable<? super T>> void walkWindows(List<Boundary> ordered, T periodStart, T periodEnd,
            Axis<T> axis, WindowSink<T> sink) {
        T cursor = periodStart;
        Boundary previous = null, unknown = null;
        for (var next : ordered) {
            T deadline = axis.deadline().apply(next);
            if (deadline.compareTo(cursor) > 0)
                sink.add(cursor, deadline.compareTo(periodEnd) < 0 ? deadline : periodEnd, unknown == null ? previous : unknown, next,
                        unknown != null);
            if (deadline.compareTo(periodEnd) >= 0)
                return;
            T nextEnd = axis.end().apply(next);
            if (nextEnd != null && nextEnd.compareTo(periodStart) <= 0) {
                // Retain an endpoint only when it establishes the window start, not an independent day-start boundary.
                T previousEnd = previous == null ? null : axis.end().apply(previous);
                if (nextEnd.equals(periodStart) && (previousEnd == null || nextEnd.compareTo(previousEnd) > 0))
                    previous = next;
                if (unknown != null && nextEnd.compareTo(axis.start().apply(unknown)) >= 0)
                    unknown = null;
            } else if (nextEnd == null) {
                unknown = next;
                if (deadline.compareTo(cursor) > 0)
                    cursor = deadline;
            } else if (nextEnd.compareTo(cursor) >= 0) {
                cursor = nextEnd;
                previous = next;
                unknown = null;
            }
            // A nested interval must never move the occupied frontier backwards.
            if (cursor.compareTo(periodEnd) >= 0)
                return;
        }
        if (cursor.compareTo(periodEnd) < 0)
            sink.add(cursor, periodEnd, unknown == null ? previous : unknown, null, unknown != null);
    }

    private static List<Opportunity> askAboutZonelessItems(DayBuild b) {
        var checkedResults = new ArrayList<Opportunity>();
        for (var window : b.results) {
            boolean isPlaceholder = window.id().equals("day-" + window.localDate());
            var checked = isPlaceholder ? window : askForTimeZoneIfAffected(window, b.zonelessByDay.get(window.localDate()));
            // A window that only exists because of the item without a zone is already covered by that day's one entry.
            boolean duplicate = checked != window && b.placeholderDays.contains(window.localDate());
            if (!duplicate)
                checkedResults.add(checked);
        }
        return checkedResults;
    }

    private static boolean touchesLocalDay(Boundary item, int leadMinutes, LocalDateTime dayStart, LocalDateTime dayEnd) {
        if (!item.localStart().minusMinutes(leadMinutes).isBefore(dayEnd))
            return false;
        return item.localEnd() == null ? !item.localStart().isBefore(dayStart) : item.localEnd().isAfter(dayStart);
    }

    private static Opportunity askForTimeZoneIfAffected(Opportunity window, List<Boundary> zoneless) {
        if (zoneless == null || window.earliestStart() == null || window.localEarliestStart() == null)
            return window;
        var touching = zoneless.stream().filter(item -> item.localStart().isBefore(window.localLatestEnd())
                && (item.localEnd() == null ? item.localStart().isAfter(window.localEarliestStart().minusSeconds(1))
                        : item.localEnd().isAfter(window.localEarliestStart()))).toList();
        if (touching.isEmpty())
            return window;
        String resolveSentence = "Resolve the timezone of " + touching.stream().map(Boundary::title).toList()
                + " before verifying this window.";
        return window.withStatus("CALENDAR_NEEDS_TIMEZONE")
                .withNote(new Opportunity.Reason(Opportunity.RESOLVE_TIMEZONE, resolveSentence));
    }

    private static Boundary originBoundary(Boundary before) {
        if (before == null || before.endingEvidence() == null || before.endingEvidence().reservationId() == null || before.flight())
            return before;
        var end = before.endingEvidence();
        return new Boundary(before.itineraryItemId(), before.title(), before.localStart(), before.localEnd(), before.start(), before.end(),
                before.timeZone(), before.timezoneSource(), end.coordinates(), before.flight(), before.hard(),
                !end.confirmed() || end.coordinates() == null, end.name(), end);
    }

    private static boolean endsAtAddedPlace(Boundary before) {
        var end = before.endingEvidence();
        return end != null && end.reservationId() == null && end.placeId() != null && end.confirmed();
    }

    private static String windowId(Set<String> ids, Boundary before, Boundary after, LocalDate date) {
        String base = (before == null ? "trip-start" : before.itineraryItemId()) + "-"
                + (after == null ? "trip-end" : after.itineraryItemId());
        return ids.add(base) ? base : base + "-day-" + date;
    }

    private static void addDaily(DayBuild b, DayFrame day, Instant rawStart, Instant end, Boundary before, Boundary after,
            boolean unknown) {
        before = originBoundary(before);
        String id = windowId(b.ids, before, after, day.date());
        if (!end.isAfter(b.now))
            return;
        Instant start = rawStart.isBefore(b.now) ? b.now : rawStart;
        if (!start.isBefore(end))
            return;
        Boundary constraint = after != null && after.start() != null
                && !requiredArrival(after, b.leads).isAfter(end) ? after : null;
        var reasons = windowReasons(b, day, end, before, after, constraint, unknown);
        String status = unknown ? "CLARIFICATION_REQUIRED"
                : before != null && b.estimated.contains(before.itineraryItemId()) ? "ESTIMATED_AVAILABILITY" : "NEEDS_ROUTE_EVALUATION";
        ZoneId zone = ZoneId.of(day.zone());
        b.results.add(new Opportunity(id, day.date(), day.zone(), unknown ? null : start, end,
                unknown ? null : Duration.between(start, end).toMinutes(), before, after,
                before == null || before.flight() ? null : before.coordinates(), status,
                unknown ? null : LocalDateTime.ofInstant(rawStart, zone), LocalDateTime.ofInstant(end, zone),
                before != null ? "PREVIOUS_ACTIVITY" : rawStart.isBefore(b.now) || rawStart.equals(b.now) ? "NOW" : "DAY_START",
                !day.date().equals(end.atZone(zone).toLocalDate()), constraint, List.copyOf(reasons)));
    }

    private static List<Opportunity.Reason> windowReasons(DayBuild b, DayFrame day, Instant end, Boundary before, Boundary after,
            Boundary constraint, boolean unknown) {
        var reasons = new ArrayList<Opportunity.Reason>();
        if (unknown)
            reasons.add(Opportunity.Reason.plain(
                    "Enter the preceding activity's expected end; this estimate will not mark it complete."));
        if (before != null && b.estimated.contains(before.itineraryItemId()))
            reasons.add(Opportunity.Reason.plain("Availability depends on your expected end, not verified completion."));
        if (before != null && (before.coordinates() == null && !endsAtAddedPlace(before) || before.flight()))
            reasons.add(Opportunity.Reason.plain("Choose the missing starting location."));
        if (constraint != null && constraint.coordinates() == null)
            reasons.add(Opportunity.Reason.plain("Confirm the next meeting point."));
        if (after != null && after.start() != null && end.equals(day.end())) {
            long gap = Duration.between(end, requiredArrival(after, b.leads)).toMinutes();
            int restMinutes = b.hours.minimumRestMinutes();
            if (gap >= 0 && gap < restMinutes && !end.atZone(ZoneId.of(day.zone())).toLocalDate().isBefore(day.date())) {
                String restSentence = "Only " + gap
                        + " minutes of potential rest/preparation time before the next required arrival; this is not guaranteed sleep or "
                        + "travel time.";
                reasons.add(new Opportunity.Reason(Opportunity.REST_TIME, restSentence));
            }
        }
        return reasons;
    }

    /** Wall-clock labels remain inspectable; they never authorize routing without resolved instants. */
    private static void calendarOnlyDay(List<Opportunity> output, Set<String> ids, LocalDateTime start, LocalDateTime end,
            List<Boundary> items, Map<Long, Integer> leads, String reason) {
        LocalDate date = start.toLocalDate();
        var ordered = items.stream().sorted(Comparator.comparing(i -> i.localStart().minusMinutes(leads.get(i.itineraryItemId()))))
                .toList();
        var axis = new Axis<LocalDateTime>(Boundary::localStart, Boundary::localEnd,
                next -> next.localStart().minusMinutes(leads.get(next.itineraryItemId())));
        walkWindows(ordered, start, end, axis,
                (from, to, before, after, unknown) -> addCalendar(output, ids, date, from, to, before, after, unknown, reason));
    }

    private static void addCalendar(List<Opportunity> output, Set<String> ids, LocalDate date, LocalDateTime start, LocalDateTime end,
            Boundary before, Boundary after, boolean unknown, String reason) {
        if (!start.isBefore(end))
            return;
        before = originBoundary(before);
        String id = windowId(ids, before, after, date);
        output.add(new Opportunity(id, date, null, null, null, null, before, after, null,
                unknown ? "CLARIFICATION_REQUIRED" : "CALENDAR_NEEDS_TIMEZONE", List.of(reason), unknown ? null : start, end,
                before == null ? "DAY_START" : "PREVIOUS_ACTIVITY", !date.equals(end.toLocalDate()), after));
    }

    public Opportunity require(Schedule schedule, Selection selected) {
        if (selected == null || !schedule.revision().equals(selected.revision()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The participant schedule changed. Refresh opportunities before searching.");
        var opportunity = schedule.opportunities().stream().filter(o -> o.id().equals(selected.id())).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "This opportunity is no longer available."));
        if (opportunity.status().equals("CLARIFICATION_REQUIRED") || opportunity.status().equals("CALENDAR_NEEDS_TIMEZONE")
                || opportunity.earliestStart() == null || opportunity.latestEnd() == null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Clarify the opportunity's schedule/completion evidence before searching.");
        return opportunity;
    }

    private static Instant strict(LocalDateTime local, String zone) {
        if (local == null || zone == null)
            return null;
        try {
            var offsets = ZoneId.of(zone).getRules().getValidOffsets(local);
            return offsets.size() == 1 ? local.toInstant(offsets.getFirst()) : null;
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    static List<String> unassignedWarnings(List<CommitmentReader.Unassigned> unassigned) {
        return unassigned.stream().map(item -> "A fixed group item " + whenText(item) + " has nobody assigned yet. "
                + "It is not assumed to apply to every traveler.").toList();
    }

    private static String overlapReason(List<CommitmentReader.Unassigned> overlapping) {
        return String.join(" ", overlapping.stream().map(item -> "A fixed group item " + whenText(item)
                + " may overlap this window and has nobody assigned yet, so this window's availability cannot be confirmed.").toList());
    }

    private static String whenText(CommitmentReader.Unassigned item) {
        if (item.start() == null)
            return "with no start time";
        var day = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
        var clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
        String from = item.start().format(day) + ", " + item.start().format(clock);
        if (item.end() == null)
            return "on " + item.start().format(day) + " at " + item.start().format(clock);
        if (item.end().toLocalDate().equals(item.start().toLocalDate()))
            return "on " + from + "\u2013" + item.end().format(clock);
        return "from " + from + " to " + item.end().format(day) + ", " + item.end().format(clock);
    }

    private static List<String> appendAll(List<String> list, List<String> values) {
        var result = new ArrayList<>(list);
        result.addAll(values);
        return List.copyOf(result);
    }

    private static String revision(String value) {
        return Hashes.sha256Hex(value);
    }
}
