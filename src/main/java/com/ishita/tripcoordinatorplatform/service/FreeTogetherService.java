package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader;
import com.ishita.tripcoordinatorplatform.intelligence.planning.ExplorationHours;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities.Opportunity;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Finds when group members are all free. Returns times and names only, not plan details. */
@Service
public class FreeTogetherService {

    public enum UnknownReason { TIME_ZONE, MIXED_TIME_ZONES, UNASSIGNED_PLAN, MISSING_DETAILS }

    public record Window(LocalDateTime localStart, LocalDateTime localEnd, int freeCount, List<String> busy) {
        public long minutes(String timeZone) {
            var zone = ZoneId.of(timeZone);
            return Duration.between(localStart.atZone(zone), localEnd.atZone(zone)).toMinutes();
        }
    }

    public record Unknown(String name, UnknownReason reason) {
    }

    public record Day(LocalDate date, String timeZone, int memberCount, List<Window> windows, List<Unknown> cantTell) {
        public List<Window> everyoneFree() {
            return windows.stream().filter(window -> window.freeCount() == memberCount).toList();
        }
    }

    /** The days, with the member schedules they were worked out from, keyed by user ID. */
    public record FreeDaysWithSchedules(List<Day> days, Map<Long, FreeTimeOpportunities.Snapshot> schedules) {
    }

    private record Slot(Instant start, Instant end) {
        boolean longEnough() {
            return Duration.between(start, end).toMinutes() >= 30;
        }

        boolean covers(Slot other) {
            return !start.isAfter(other.start) && !end.isBefore(other.end);
        }
    }

    private record Member(Long userId, FreeTimeOpportunities.Snapshot snapshot, String name, ExplorationHours hours,
                          List<CommitmentReader.Scheduled> plans, List<LocalDate> tripDates, Map<LocalDate, List<Opportunity>> days) {
        List<Opportunity> on(LocalDate date) {
            return days.getOrDefault(date, List.of());
        }

        List<CommitmentReader.Scheduled> plansOn(LocalDate date) {
            return plans.stream().filter(plan -> fallsOn(plan, date)).toList();
        }

        private static boolean fallsOn(CommitmentReader.Scheduled plan, LocalDate date) {
            if (plan.start() == null) {
                return false;
            }
            LocalDate firstDay = plan.start().toLocalDate();
            LocalDate lastDay = plan.end() == null ? firstDay : plan.end().toLocalDate();
            return !firstDay.isAfter(date) && !lastDay.isBefore(date);
        }

        Stream<String> zones() {
            return Stream.concat(
                    days.values().stream().flatMap(List::stream).map(Opportunity::timeZone),
                    plans.stream().map(CommitmentReader.Scheduled::timeZone));
        }

        // With no saved zone or plan that day, the window's zone was borrowed from another day.
        boolean hasZoneOn(LocalDate date) {
            return hours.day(date).timeZone() != null || hours.timeZone() != null || !plansOn(date).isEmpty();
        }
    }

    private final TripAccessService access;
    private final TripMemberRepository members;
    private final FreeTimeOpportunities freeTime;

    public FreeTogetherService(TripAccessService access, TripMemberRepository members, FreeTimeOpportunities freeTime) {
        this.access = access;
        this.members = members;
        this.freeTime = freeTime;
    }

    public List<Day> forTrip(Long actorId, Long tripId, Instant now) {
        return read(actorId, tripId, now).days();
    }

    /** Like forTrip, but only these members have to be free. */
    public List<Day> forMembers(Long actorId, Long tripId, Set<Long> userIds, Instant now) {
        return read(actorId, tripId, userIds::contains, now).days();
    }

    public FreeDaysWithSchedules read(Long actorId, Long tripId, Instant now) {
        return read(actorId, tripId, userId -> true, now);
    }

    private FreeDaysWithSchedules read(Long actorId, Long tripId, Predicate<Long> hasToBeFree, Instant now) {
        if (access.requireMember(tripId, actorId).getTrip().getTripType() != TripType.GROUP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Free time together is only for group trips");
        }
        List<Member> group = members.findByTrip_Id(tripId).stream()
                .sorted(Comparator.comparing(TripMember::getId))
                .map(member -> readMember(tripId, member, now))
                .toList();
        List<Member> needed = group.stream().filter(member -> hasToBeFree.test(member.userId())).toList();
        // Use all trip dates: a fully booked day has no free windows but should still be listed.
        var dates = group.stream().flatMap(member -> member.tripDates().stream())
                .collect(Collectors.toCollection(TreeSet::new));
        String tripZone = mostCommonZone(group.stream().flatMap(Member::zones));
        var days = dates.stream()
                .map(date -> buildDay(date, group, needed, tripZone, now))
                .filter(Objects::nonNull)
                .toList();
        return new FreeDaysWithSchedules(days, group.stream().collect(Collectors.toMap(Member::userId, Member::snapshot,
                (first, second) -> first, LinkedHashMap::new)));
    }

    private Member readMember(Long tripId, TripMember member, Instant now) {
        var snapshot = freeTime.snapshot(tripId, member.getUser().getId(), Map.of(), Map.of(), now);
        var schedule = snapshot.schedule();
        var tripDates = schedule.tripStart().datesUntil(schedule.tripEnd().plusDays(1)).toList();
        return new Member(member.getUser().getId(), snapshot, member.getUser().getDisplayName(), schedule.hours(),
                snapshot.commitments(), tripDates, schedule.opportunities().stream().collect(Collectors.groupingBy(Opportunity::localDate)));
    }

    private static Day buildDay(LocalDate date, List<Member> everyone, List<Member> needed, String tripZone, Instant now) {
        // The zone comes from everyone, since the members who have to be free may not have one saved.
        String dayZone = mostCommonZone(everyone.stream()
                .filter(member -> member.hasZoneOn(date))
                .flatMap(member -> member.on(date).stream())
                .map(Opportunity::timeZone));
        String zone = dayZone != null ? dayZone : tripZone;
        if (zone != null && isOver(date, needed, ZoneId.of(zone), now)) {
            return null;
        }
        var cantTell = needed.stream().flatMap(member -> cantTell(member, date, zone).stream()).toList();
        if (!cantTell.isEmpty()) {
            return new Day(date, zone, needed.size(), List.of(), cantTell);
        }
        // Nobody has a plan or a saved zone anywhere on the trip, so there are no times to compare.
        if (zone == null) {
            return null;
        }
        var free = needed.stream().map(member -> slots(member, date, ZoneId.of(zone), now)).toList();
        List<Slot> overlapping = free.stream().reduce(FreeTogetherService::overlap).orElseThrow();
        List<Slot> shared = overlapping.stream().filter(Slot::longEnough).toList();
        // With two people, a partial window would just be one person on their own.
        if (shared.isEmpty() && needed.size() == 2) {
            return new Day(date, zone, needed.size(), List.of(), List.of());
        }
        List<Window> windows = shared.isEmpty()
                ? bestPartial(needed, free, ZoneId.of(zone))
                : shared.stream().map(slot -> toWindow(slot, ZoneId.of(zone), needed.size(), List.of())).toList();
        return new Day(date, zone, needed.size(), windows, List.of());
    }

    private static boolean isOver(LocalDate date, List<Member> group, ZoneId zone, Instant now) {
        return group.stream()
                .map(member -> member.hours().day(date))
                .map(hours -> date.plusDays(hours.endDayOffset()).atTime(hours.dayEnd()).atZone(zone).toInstant())
                .noneMatch(end -> end.isAfter(now));
    }

    private static String mostCommonZone(Stream<String> zones) {
        Map<String, Long> counts = zones.filter(Objects::nonNull)
                .collect(Collectors.groupingBy(Function.identity(), LinkedHashMap::new, Collectors.counting()));
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private static Optional<Unknown> cantTell(Member member, LocalDate date, String zone) {
        var plans = member.plansOn(date);
        return member.on(date).stream()
                .filter(window -> !canCompare(window, plans, zone))
                .findFirst()
                .map(window -> new Unknown(member.name(), reason(window, plans)));
    }

    private static boolean canCompare(Opportunity window, List<CommitmentReader.Scheduled> plans, String zone) {
        if (window.status().equals("CLARIFICATION_REQUIRED")) {
            return false;
        }
        if (!window.status().equals("CALENDAR_NEEDS_TIMEZONE")) {
            return true;
        }
        if (window.reasonsByCode().containsKey(Opportunity.RESOLVE_TIMEZONE)) {
            return false;
        }
        // These are bare clock times, which can only be read in the day's zone if every plan that day is in it.
        return plans.stream().allMatch(plan -> zone != null && zone.equals(plan.timeZone()));
    }

    private static UnknownReason reason(Opportunity window, List<CommitmentReader.Scheduled> plans) {
        if (window.reasonsByCode().containsKey(Opportunity.UNASSIGNED_PLAN)) {
            return UnknownReason.UNASSIGNED_PLAN;
        }
        if (window.status().equals("CLARIFICATION_REQUIRED")) {
            return UnknownReason.MISSING_DETAILS;
        }
        boolean zoneMissing = window.reasonsByCode().containsKey(Opportunity.RESOLVE_TIMEZONE)
                || plans.stream().anyMatch(plan -> plan.timeZone() == null);
        return zoneMissing ? UnknownReason.TIME_ZONE : UnknownReason.MIXED_TIME_ZONES;
    }

    private static List<Slot> slots(Member member, LocalDate date, ZoneId zone, Instant now) {
        boolean hasZone = member.hasZoneOn(date);
        return member.on(date).stream()
                .map(window -> toSlot(window, hasZone, zone))
                .map(slot -> slot.start().isBefore(now) ? new Slot(now, slot.end()) : slot)
                .filter(slot -> slot.start().isBefore(slot.end()))
                .sorted(Comparator.comparing(Slot::start))
                .toList();
    }

    private static Slot toSlot(Opportunity window, boolean hasZone, ZoneId zone) {
        if (hasZone && window.earliestStart() != null) {
            return new Slot(window.earliestStart(), window.latestEnd());
        }
        return new Slot(window.localEarliestStart().atZone(zone).toInstant(),
                window.localLatestEnd().atZone(zone).toInstant());
    }

    private static List<Slot> overlap(List<Slot> first, List<Slot> second) {
        var shared = new ArrayList<Slot>();
        for (Slot a : first) {
            for (Slot b : second) {
                Instant start = a.start().isAfter(b.start()) ? a.start() : b.start();
                Instant end = a.end().isBefore(b.end()) ? a.end() : b.end();
                if (start.isBefore(end)) {
                    shared.add(new Slot(start, end));
                }
            }
        }
        return shared;
    }

    /** The window with the most people free; the longest one if several tie. */
    private static List<Window> bestPartial(List<Member> group, List<List<Slot>> free, ZoneId zone) {
        var allSlots = free.stream().flatMap(List::stream).toList();
        Slot best = null;
        List<String> bestBusy = List.of();
        int bestCount = 0;
        for (Slot startsAt : allSlots) {
            for (Slot endsAt : allSlots) {
                Slot candidate = new Slot(startsAt.start(), endsAt.end());
                if (!candidate.longEnough()) {
                    continue;
                }
                var busy = new ArrayList<String>();
                for (int i = 0; i < group.size(); i++) {
                    if (free.get(i).stream().noneMatch(slot -> slot.covers(candidate))) {
                        busy.add(group.get(i).name());
                    }
                }
                int count = group.size() - busy.size();
                if (count == 0) {
                    continue;
                }
                if (count > bestCount || (count == bestCount && isLonger(candidate, best))) {
                    best = candidate;
                    bestBusy = busy;
                    bestCount = count;
                }
            }
        }
        return best == null ? List.of() : List.of(toWindow(best, zone, bestCount, bestBusy));
    }

    private static boolean isLonger(Slot slot, Slot other) {
        return Duration.between(slot.start(), slot.end()).compareTo(Duration.between(other.start(), other.end())) > 0;
    }

    private static Window toWindow(Slot slot, ZoneId zone, int freeCount, List<String> busy) {
        return new Window(LocalDateTime.ofInstant(slot.start(), zone),
                LocalDateTime.ofInstant(slot.end(), zone), freeCount, busy);
    }
}
