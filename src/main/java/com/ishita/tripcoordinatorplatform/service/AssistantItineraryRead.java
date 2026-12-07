package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Error;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Failure;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ItineraryEntry;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ItineraryKind;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ItineraryRead;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadItinerary;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader;
import com.ishita.tripcoordinatorplatform.intelligence.commitment.CommitmentReader.Scheduled;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lets Ask AI read the whole itinerary of the conversation's trip, marking which items include the asker. Database only, no Google calls. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AssistantItineraryRead {
    private final TripAccessService access;
    private final CommitmentReader commitments;
    private final ItineraryItemRepository items;
    private final ItineraryItemParticipantRepository participants;

    public AssistantItineraryRead(TripAccessService access, CommitmentReader commitments, ItineraryItemRepository items,
                                  ItineraryItemParticipantRepository participants) {
        this.access = access;
        this.commitments = commitments;
        this.items = items;
        this.participants = participants;
    }

    @Transactional(readOnly = true)
    public Result read(Long conversationTripId, Long actorId, ReadItinerary call) {
        Long tripId = conversationTripId != null ? conversationTripId : call.tripId();
        if (tripId == null)
            return new Failure(Error.INVALID_ARGUMENT, "This conversation has no trip to read; pass a tripId.");
        if (call.fromDate() != null && call.toDate() != null && call.fromDate().isAfter(call.toDate()))
            return new Failure(Error.INVALID_ARGUMENT, "fromDate must not be after toDate.");
        access.requireMembership(tripId, actorId);
        var snapshot = commitments.snapshot(tripId, actorId);
        var from = call.fromDate() == null || call.fromDate().isBefore(snapshot.tripStart()) ? snapshot.tripStart() : call.fromDate();
        var to = call.toDate() == null || call.toDate().isAfter(snapshot.tripEnd()) ? snapshot.tripEnd() : call.toDate();
        var yours = snapshot.assigned().stream().map(Scheduled::id).collect(Collectors.toSet());
        var matching = commitments.readTrip(tripId, actorId).stream()
                .filter(item -> overlaps(item, from, to))
                .sorted(Comparator.comparing(Scheduled::start).thenComparing(Scheduled::id))
                .toList();
        var shown = matching.stream().limit(ReadOnlyAssistantTool.MAX_ITINERARY_ITEMS).toList();
        Map<Long, ItineraryItem> saved = items.findByItinerary_Trip_IdAndIdIn(tripId, shown.stream().map(Scheduled::id).toList()).stream()
                .collect(Collectors.toMap(ItineraryItem::getId, Function.identity()));
        Map<Long, List<String>> going = participants.findByItineraryItem_Itinerary_Trip_Id(tripId).stream()
                .collect(Collectors.groupingBy(p -> p.getItineraryItem().getId(),
                        Collectors.mapping(p -> p.getTripMember().getUser().getDisplayName(), Collectors.toList())));
        var entries = shown.stream().filter(item -> saved.containsKey(item.id()))
                .map(item -> entry(item, saved.get(item.id()), yours.contains(item.id()), going.getOrDefault(item.id(), List.of())))
                .toList();
        return new ItineraryRead(from, to, entries, matching.size() > shown.size());
    }

    private static boolean overlaps(Scheduled item, LocalDate from, LocalDate to) {
        LocalDate first = item.start().toLocalDate();
        // A flight's landing is not kept, so an end before the start means the item covers only its start day.
        boolean singleDay = item.end() == null || item.end().isBefore(item.start());
        LocalDate last = singleDay ? first : item.end().toLocalDate();
        return !first.isAfter(to) && !last.isBefore(from);
    }

    private static LocalDateTime toMinute(LocalDateTime time) {
        return time == null ? null : time.truncatedTo(ChronoUnit.MINUTES);
    }

    private static ItineraryEntry entry(Scheduled item, ItineraryItem saved, boolean includesYou, List<String> going) {
        boolean stopLabel = ExplorePlanService.STOP_LABEL.equals(item.title());
        boolean isStop = item.reservationId() == null && stopLabel && PlaceIds.isValid(item.googlePlaceId());
        var kind = item.reservationId() != null ? ItineraryKind.BOOKING : isStop ? ItineraryKind.EXPLORE_STOP : ItineraryKind.OTHER;
        var reservation = saved.getReservation();
        return new ItineraryEntry(item.id(), toMinute(item.start()), toMinute(item.end()), item.timeZone(), kind, saved.getFlexibility(),
                stopLabel ? null : item.title(), item.reservationId(), reservation == null ? null : reservation.getType(),
                isStop ? item.googlePlaceId() : null, includesYou, going);
    }
}
