package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.SuggestedChange;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.auth.CoreTripOperations;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.ActivityStatus;
import com.ishita.tripcoordinatorplatform.model.AIMessageChange;
import com.ishita.tripcoordinatorplatform.model.AIMessageChange.Kind;
import com.ishita.tripcoordinatorplatform.model.AIMessageChange.Status;
import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.repository.AIMessageChangeRepository;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.response.AIConversationResponse.Change;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Checks the changes Ask AI suggests, saves them with the answer, and applies one only when the traveller confirms it. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AssistantChanges {
    private final AIConversationService conversations;
    private final AIMessageChangeRepository changes;
    private final TripAccessService access;
    private final TripRepository trips;
    private final DestinationRepository destinations;
    private final ItineraryItemRepository items;
    private final ItineraryItemService itemService;
    private final ItineraryItemParticipantService participants;
    private final ActivityService activities;
    private final CoreTripOperations operations;
    private final ShownPlaceWindows shownWindows;

    public AssistantChanges(AIConversationService conversations, AIMessageChangeRepository changes,
            TripAccessService access, TripRepository trips, DestinationRepository destinations, ItineraryItemRepository items,
            ItineraryItemService itemService, ItineraryItemParticipantService participants, ActivityService activities,
            CoreTripOperations operations, ShownPlaceWindows shownWindows) {
        this.conversations = conversations;
        this.changes = changes;
        this.access = access;
        this.trips = trips;
        this.destinations = destinations;
        this.items = items;
        this.itemService = itemService;
        this.participants = participants;
        this.activities = activities;
        this.operations = operations;
        this.shownWindows = shownWindows;
    }

    public record Checked(List<AIMessageChange.Draft> kept, Map<String, Integer> dropped) {}

    /** Keeps the suggestions that are safe to show. An invalid one is dropped, never the whole answer. */
    @Transactional(readOnly = true)
    public Checked check(Long tripId, Long actor, List<SuggestedChange> asked, LookupHistory history) {
        var trip = trips.findById(tripId).orElseThrow();
        var kept = new ArrayList<AIMessageChange.Draft>();
        var dropped = new TreeMap<String, Integer>();
        for (var change : asked) {
            try {
                kept.add(draft(trip, actor, change, history));
            } catch (CodedStatusException invalid) {
                dropped.merge(invalid.code(), 1, Integer::sum);
            }
        }
        return new Checked(kept, dropped);
    }

    private AIMessageChange.Draft draft(Trip trip, Long actor, SuggestedChange change, LookupHistory history) {
        var kind = Kind.valueOf(change.kind().name());
        if (kind == Kind.ADD_PLACE) {
            var windows = windowsOf(trip.getId(), actor, change.placeId(), history);
            if (windows.isEmpty())
                throw refuse("PLACE_NOT_OFFERED", "That place was not suggested in this conversation.");
            // time() refuses text that is neither an HH:mm time nor a full date and time.
            if (parseClock(change.startAt()) == null)
                time(change.startAt());
            if (parseClock(change.endAt()) == null)
                time(change.endAt());
            if (needsDay(windows, change))
                throw refuse("AMBIGUOUS_DAY", "A time without a date does not say which day's free time to use.");
            Placed placed = null;
            for (var candidate : windows) {
                placed = placeInWindow(candidate, change.startAt(), change.endAt()).orElse(null);
                if (placed != null)
                    break;
            }
            if (placed == null)
                throw refuse("OUTSIDE_WINDOW", "The time must be inside the free time the place was suggested for.");
            var start = placed.start();
            var end = placed.end();
            var window = placed.window();
            requireTimes(trip, start, end);
            Long destinationId = destinationFor(trip.getId(), start.toLocalDate());
            return new AIMessageChange.Draft(trip.getId(), kind, null, change.placeId(), destinationId, start, end, window.timeZone());
        }
        var entry = change.itemId() == null ? null : history.itineraryItems.get(change.itemId());
        if (entry == null)
            throw refuse("ITEM_NOT_READ", "That plan was not read in this answer.");
        requireChangeable(trip.getId(), actor, entry.itemId());
        if (kind == Kind.REMOVE)
            return new AIMessageChange.Draft(trip.getId(), kind, entry.itemId(), null, null, null, null, entry.timeZone());
        var start = time(change.startAt());
        var end = time(change.endAt());
        requireTimes(trip, start, end);
        return new AIMessageChange.Draft(trip.getId(), kind, entry.itemId(), null, null, start, end, entry.timeZone());
    }

    // A time with no date is ambiguous when the place was offered for windows on different days.
    private static boolean needsDay(List<ExploreWindow> windows, SuggestedChange change) {
        boolean severalDays = windows.stream().map(w -> w.localStart().toLocalDate()).distinct().count() > 1;
        return severalDays && (parseClock(change.startAt()) != null || parseClock(change.endAt()) != null);
    }

    // A place offered this turn has its window kept; one from an earlier message is looked up from that message.
    private List<ExploreWindow> windowsOf(Long tripId, Long actor, String placeId, LookupHistory history) {
        if (placeId == null)
            return List.of();
        if (history.offeredWindow != null && history.offeredPlaces.containsKey(placeId))
            return List.of(history.offeredWindow);
        return shownWindows.windowsFor(tripId, actor, history.id, placeId);
    }

    private Long destinationFor(Long tripId, LocalDate day) {
        return DestinationDays.covering(destinations.findByTrip_Id(tripId), day).map(Destination::getId)
                .orElseThrow(() -> refuse("NO_DESTINATION", "No destination of this trip covers that day."));
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);

    private static LocalDateTime time(String text) {
        if (text == null)
            throw refuse("BAD_TIME", "The time is not a valid date and time.");
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException invalid) {
            throw refuse("BAD_TIME", "The time is not a valid date and time.");
        }
    }

    // Null when the text is not an HH:mm time.
    private static LocalTime parseClock(String text) {
        if (text == null)
            return null;
        try {
            return LocalTime.parse(text, CLOCK);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private record Placed(ExploreWindow window, LocalDateTime start, LocalDateTime end) {}

    // A bare clock time uses the window's day; an end before the start rolls to the next day.
    private static Optional<Placed> placeInWindow(ExploreWindow window, String startText, String endText) {
        var start = resolve(startText, window.localStart().toLocalDate());
        if (parseClock(startText) != null && start.isBefore(window.localStart()))
            start = start.plusDays(1);
        var end = resolve(endText, start.toLocalDate());
        if (!end.isAfter(start) && parseClock(endText) != null)
            end = end.plusDays(1);
        if (start.isBefore(window.localStart()) || end.isAfter(window.localEnd()))
            return Optional.empty();
        return Optional.of(new Placed(window, start, end));
    }

    private static LocalDateTime resolve(String text, LocalDate day) {
        var at = parseClock(text);
        return at == null ? time(text) : day.atTime(at);
    }

    private static void requireTimes(Trip trip, LocalDateTime start, LocalDateTime end) {
        if (!end.isAfter(start))
            throw refuse("END_NOT_AFTER_START", "The end must be after the start.");
        if (start.toLocalDate().isBefore(trip.getStartDate()) || end.toLocalDate().isAfter(trip.getEndDate()))
            throw refuse("OUTSIDE_TRIP", "The time must be within the trip dates.");
    }

    // The same rules as the itinerary's own edit and delete: the item is in this trip, the traveller may change it, and it can move.
    private ItineraryItem requireChangeable(Long tripId, Long actor, Long itemId) {
        var item = items.findByIdAndItinerary_Trip_Id(itemId, tripId)
                .orElseThrow(() -> refuse("ITEM_GONE", "That plan is no longer on the itinerary."));
        try {
            participants.requireOnItemOrOwner(tripId, itemId, actor);
        } catch (ResponseStatusException notAllowed) {
            throw refuse("NOT_ALLOWED", "Only people on this plan or the trip owner can change it.");
        }
        if (!item.getFlexibility().canBeMovedFreely())
            throw refuse("NOT_MOVABLE", "This plan is fixed, so it can't be changed here.");
        if (ItineraryItemService.isDocumentLinked(item))
            throw refuse("DOCUMENT_LINKED", "This plan comes from a booking document, so it can't be changed here.");
        return item;
    }

    // Runs under the same trip write lock and editor check as a manual itinerary edit.
    public Change confirm(Long tripId, UUID conversationId, Long actor, Long changeId) {
        conversations.authorize(tripId, conversationId, actor);
        Long trip = changes.findTripInConversation(changeId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Change not found"));
        return operations.write(trip, () -> apply(trip, conversationId, actor, changeId));
    }

    private Change apply(Long trip, UUID conversationId, Long actor, Long changeId) {
        var change = lockPending(conversationId, changeId);
        var member = access.requireMember(trip, actor);
        var tripEntity = trips.findById(trip).orElseThrow();
        switch (change.getKind()) {
            case MOVE -> {
                var item = requireChangeable(trip, actor, change.getItemId());
                requireTimes(tripEntity, change.getStartAt(), change.getEndAt());
                itemService.updateItineraryItemTimes(trip, item, change.getStartAt(), change.getEndAt());
            }
            case REMOVE -> {
                requireChangeable(trip, actor, change.getItemId());
                itemService.deleteItineraryItem(trip, change.getItemId());
            }
            case ADD_PLACE -> {
                requireTimes(tripEntity, change.getStartAt(), change.getEndAt());
                int minutes = (int) Duration.between(change.getStartAt(), change.getEndAt()).toMinutes();
                var saved = activities.createActivity(trip, change.getDestinationId(),
                        ExplorePlanService.newStopActivity(change.getPlaceId(), minutes));
                saved.setStatus(ActivityStatus.PLANNED);
                // Only the traveller who confirmed goes, not the whole group.
                itemService.createItineraryItem(trip, ExplorePlanService.newStopItem(saved.getId(), change.getStartAt(),
                        change.getEndAt(), change.getTimeZone(), member.getId()));
            }
        }
        return decide(change, Status.DONE);
    }

    @Transactional
    public Change skip(Long tripId, UUID conversationId, Long actor, Long changeId) {
        conversations.owned(tripId, conversationId, actor, true);
        return decide(lockPending(conversationId, changeId), Status.SKIPPED);
    }

    private AIMessageChange lockPending(UUID conversationId, Long changeId) {
        var change = changes.lockInConversation(changeId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Change not found"));
        if (change.getStatus() != Status.PENDING)
            throw new CodedStatusException(HttpStatus.CONFLICT, "ALREADY_DECIDED", "This change has already been decided.");
        return change;
    }

    private Change decide(AIMessageChange change, Status status) {
        change.decide(status);
        return AIConversationService.change(changes.saveAndFlush(change));
    }

    private static CodedStatusException refuse(String code, String message) {
        return new CodedStatusException(HttpStatus.CONFLICT, code, message);
    }
}
