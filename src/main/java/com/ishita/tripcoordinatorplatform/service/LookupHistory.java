package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantProgress;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.BookingSearch;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.PendingSearch;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.PendingTripSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverBookings;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverTrips;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Discovery;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.GroupOutcome;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Information;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ItineraryRead;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Trips;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import com.ishita.tripcoordinatorplatform.response.GroupExplorePlace;
import com.openai.models.responses.ResponseInputItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// What one turn has looked up and learned so far, and the paging state it passes on to the next turn.
final class LookupHistory {
    final Long tripId;
    // The trip the conversation was started on; a chat started without a trip route can still have one.
    Long conversationTripId;
    final UUID id;
    final Long actor;
    final AIConversationTurnService.Claim claim;
    // createdAt is persisted once; retries and recovery retain this temporal reference.
    final Instant asOf;
    final List<ResponseInputItem> input = new ArrayList<>();
    final Set<String> callIds = new HashSet<>();
    final Set<Long> identified = new LinkedHashSet<>();
    final Map<Long, Long> bookingTrips = new LinkedHashMap<>();
    final Set<Long> identifiedTrips = new LinkedHashSet<>();
    final Map<Long, BookingInformation> information = new LinkedHashMap<>();
    final Map<ReadOnlyAssistantTool.Call, String> successfulReads = new LinkedHashMap<>();
    // Explore stays out of successfulReads because re-running it before saving would spend Google budget again.
    final Map<String, ExploreCard> offeredPlaces = new LinkedHashMap<>();
    final Map<String, GroupExplorePlace> offeredGroupPlaces = new LinkedHashMap<>();
    // Place ids of Explore stops from the itinerary this turn and any start the traveller named; they have no card or name here.
    final Set<String> itineraryPlaces = new LinkedHashSet<>();
    // Items readItinerary returned this turn, by id; a suggested change may only name one of these.
    final Map<Long, ReadOnlyAssistantTool.ItineraryEntry> itineraryItems = new LinkedHashMap<>();
    // The trip each of those items was read from; it matters when the chat itself has no trip.
    final Map<Long, Long> itemTrips = new LinkedHashMap<>();
    final Map<String, Pattern> offeredNames = new LinkedHashMap<>();
    String offeredWindowId;
    String offeredStartAt;
    String offeredTimeZone;
    // The window the offered places were searched for; a change adding one must fit inside it.
    ExploreWindow offeredWindow;
    // The start place a startFrom search used, kept with the saved places so "Plan this" starts from the same place.
    String offeredStartPlaceId;
    boolean exploreSearched;
    // The step shown while the model works on after the last lookup.
    AssistantProgress.Stage afterLookup = AssistantProgress.Stage.CHECKING;
    PendingSearch pending;
    PendingTripSearch pendingTrips;
    int calls, modelCalls, preloadCharacters;
    boolean preloading;
    final Map<BookingSearch, Set<Long>> searchedGroups = new LinkedHashMap<>();
    final Map<DiscoverBookings, Integer> discoveryArguments = new LinkedHashMap<>();
    private final Instant deadline = Instant.now().plusSeconds(240);
    private final AIConversationTurnService turns;

    LookupHistory(Long tripId, UUID id, Long actor, AIConversationTurnService.Claim claim, AIConversationTurnService turns) {
        this.tripId = tripId;
        this.id = id;
        this.actor = actor;
        this.claim = claim;
        this.turns = turns;
        asOf = claim.turn().createdAt();
        pending = claim.context().pendingSearch();
        pendingTrips = claim.context().pendingTripSearch();
    }

    Long chatTripId() {
        return tripId != null ? tripId : conversationTripId;
    }

    void checkAccess() {
        if (!Instant.now().isBefore(deadline))
            throw new AnswerError("TURN_TIME_LIMIT");
        turns.requireActive(tripId, id, actor, claim.turn().requestId());
    }

    void remember(ReadOnlyAssistantTool.Call call, Result result, String serialized) {
        if (result instanceof Trips t) {
            if (t.value().status() != TripDiscoveryService.Status.INVALID_CRITERIA) {
                t.value().candidates().forEach(candidate -> identifiedTrips.add(candidate.tripId()));
                successfulReads.put(call, serialized);
                var criteria = ((DiscoverTrips) call).criteria();
                if (t.value().hasMore())
                    pendingTrips = new PendingTripSearch(criteria, t.value().page() + 1, t.value().totalMatches());
                else if (pendingTrips != null && sameTripSearch(pendingTrips.criteria(), criteria))
                    pendingTrips = null;
            }
        } else if (result instanceof Discovery d) {
            var value = d.value();
            for (var detail : d.details())
                if (detail.information() != null)
                    information.put(detail.reservationId(), detail.information());
            for (var candidate : value.candidates()) {
                Long target = candidate.tripId() != null ? candidate.tripId() : d.tripId();
                identified.add(candidate.reservationId());
                bookingTrips.put(candidate.reservationId(),
                        target);
                identifiedTrips.add(target);
            }
            if (value.status() == BookingDiscoveryResult.Status.UNIQUE || value.status() == BookingDiscoveryResult.Status.AMBIGUOUS
                    || value.status() == BookingDiscoveryResult.Status.NO_MATCH) {
                successfulReads.put(call, serialized);
                if (d.tripId() != null)
                    identifiedTrips.add(d.tripId());
                var search = (DiscoverBookings) call;
                if (!preloading) {
                    var descriptor = new BookingSearch(search.criteria(), d.tripId(), search.scope(), search.daySearch());
                    searchedGroups.remove(descriptor);
                    searchedGroups.put(descriptor, value.candidates().stream().map(candidate -> candidate.reservationId())
                            .collect(Collectors.toSet()));
                }
                if (value.hasMoreCandidates())
                    pending = new PendingSearch(search.criteria(), value.page() + 1, value.totalMatches(), d.tripId(), search.scope(),
                            search.daySearch());
                else if (pending != null && pending.scope() == search.scope() && Objects.equals(pending.daySearch(), search.daySearch())
                        && Objects.equals(pending.tripId(), d.tripId()) && sameSearch(pending.criteria(), search.criteria()))
                    pending = null;
            }
        } else if (result instanceof Information i) {
            information.put(i.value().reservationId(), i.value());
            identified.add(i.value().reservationId());
            bookingTrips.put(i.value().reservationId(), i.tripId());
            identifiedTrips.add(i.tripId());
            successfulReads.put(call, serialized);
        } else if (result instanceof ItineraryRead read) {
            successfulReads.put(call, serialized);
            Long readTrip = chatTripId() != null ? chatTripId() : ((ReadOnlyAssistantTool.ReadItinerary) call).tripId();
            for (var item : read.items()) {
                itineraryItems.put(item.itemId(), item);
                itemTrips.put(item.itemId(), readTrip);
                if (item.kind() == ReadOnlyAssistantTool.ItineraryKind.EXPLORE_STOP && item.placeId() != null)
                    itineraryPlaces.add(item.placeId());
            }
        } else if (result instanceof GroupOutcome group) {
            if (group.windowId() != null) {
                offeredWindow = group.window();
                offeredTimeZone = group.timeZone();
            }
            for (var place : group.cards()) {
                offeredGroupPlaces.put(place.placeId(), place);
                if (!place.name().isBlank())
                    offeredNames.put(place.placeId(), wholeWord(place.name().strip()));
            }
        } else if (result instanceof ExploreOutcome outcome) {
            if (outcome.startPlaceId() != null)
                itineraryPlaces.add(outcome.startPlaceId());
            // A window list is not a search: it must not wipe the window the offered places were found for.
            if (outcome.windowId() != null) {
                offeredWindowId = outcome.windowId();
                offeredStartAt = call instanceof ExploreSearch search ? search.startAt() : null;
                offeredTimeZone = outcome.timeZone();
                offeredWindow = outcome.window();
                offeredStartPlaceId = outcome.startPlaceId();
            }
            var shown = new HashSet<String>();
            outcome.places().forEach(place -> shown.add(place.placeId()));
            for (var card : outcome.cards())
                if (shown.contains(card.place().placeId())) {
                    offeredPlaces.put(card.place().placeId(), card);
                    if (!card.name().isBlank())
                        offeredNames.put(card.place().placeId(), wholeWord(card.name().strip()));
                }
        }
    }

    void rememberSummary(DiscoverTrips tripsCall, Trips trips, String tripsFull, DiscoverBookings bookingsCall,
            Discovery bookings, String bookingsFull) {
        if (trips.value().status() != TripDiscoveryService.Status.INVALID_CRITERIA) {
            trips.value().candidates().forEach(candidate -> identifiedTrips.add(candidate.tripId()));
            successfulReads.put(tripsCall, tripsFull);
        }
        for (var candidate : bookings.value().candidates()) {
            Long target = candidate.tripId() != null ? candidate.tripId() : bookings.tripId();
            identified.add(candidate.reservationId());
            bookingTrips.put(candidate.reservationId(), target);
            identifiedTrips.add(target);
        }
        successfulReads.put(bookingsCall, bookingsFull);
    }

    private boolean sameTripSearch(TripDiscoveryService.Criteria a, TripDiscoveryService.Criteria b) {
        return new TripDiscoveryService.Criteria(a.tripId(), a.name(), a.date(), a.fromDate(), a.toDate(), 0, a.pageSize())
                .equals(new TripDiscoveryService.Criteria(b.tripId(), b.name(), b.date(), b.fromDate(), b.toDate(), 0, b.pageSize()));
    }

    private boolean sameSearch(BookingDiscoveryCriteria a, BookingDiscoveryCriteria b) {
        // Pages belong to the same search only when their mode, filters and page size match.
        return new BookingDiscoveryCriteria(a.reservationId(), a.bookingReference(), a.name(), a.provider(), a.type(), a.date(),
                a.fromDate(), a.toDate(), a.contextReservationId(), 0, a.pageSize(), a.mode())
                .equals(new BookingDiscoveryCriteria(b.reservationId(), b.bookingReference(), b.name(), b.provider(), b.type(), b.date(),
                        b.fromDate(), b.toDate(), b.contextReservationId(), 0, b.pageSize(), b.mode()));
    }

    private static Pattern wholeWord(String name) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
