package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;

import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.BookingSearch;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.ResourceReference;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.ResourceType;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverBookings;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverTrips;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Discovery;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Failure;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadBooking;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Trips;
import com.ishita.tripcoordinatorplatform.assistant.TripNotesMessage;
import com.ishita.tripcoordinatorplatform.assistant.TripSummaryPreload;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.ResponseInputItem;
import java.util.LinkedHashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

// The facts about the trips the question starts from, put in front of the model before its first answer.
final class StartingTripFacts {
    // Same logger as the service so every Ask AI log line keeps one source.
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    final Long initialTripId;
    final Long selectedTripId;
    private final LookupHistory history;
    private final LookupRunner runner;
    private final AIConversationService conversations;
    private final DestinationRepository destinationRepository;
    private final TripRepository tripRepository;
    private final JsonMapper json;

    StartingTripFacts(LookupHistory history, LookupRunner runner, AIConversationService conversations,
            DestinationRepository destinationRepository, TripRepository tripRepository, JsonMapper json, Long initialTripId,
            Long selectedTripId) {
        this.history = history;
        this.runner = runner;
        this.conversations = conversations;
        this.destinationRepository = destinationRepository;
        this.tripRepository = tripRepository;
        this.json = json;
        this.initialTripId = initialTripId;
        this.selectedTripId = selectedTripId;
    }

    /**
     * True when a carried-over booking should be read again this turn. While the conversation is about one trip, only that
     * trip's bookings are; with no trip focus (for example after the user asked about all trips) every trip's are, so a
     * follow-up such as "what time is the first one?" still needs no extra lookup.
     */
    private boolean belongsToConversationScope(Long bookingTripId, Long conversationTrip) {
        return conversationTrip == null || bookingTripId == null || conversationTrip.equals(bookingTripId);
    }

    private boolean replaysSearch(BookingSearch search, Long conversationTrip) {
        if (conversationTrip == null)
            return true;
        if (search.scope() == BookingScope.ALL_ACCESSIBLE_TRIPS)
            return false;
        return search.tripId() == null || conversationTrip.equals(search.tripId());
    }

    void preloadFocus() {
        var references = new LinkedHashSet<ResourceReference>();
        var focus = history.claim.context().focus();
        if (focus != null && focus.type() == ResourceType.BOOKING)
            references.add(conversations.bookingReference(initialTripId, focus));
        var working = history.claim.context().workingSet();
        Long conversationTrip = history.claim.context().focusTripId();
        if (working != null) {
            working.group().stream().filter(ref -> belongsToConversationScope(ref.tripId(), conversationTrip))
                    .limit(ConversationContext.MAX_PRELOADED_GROUP)
                    .map(ref -> conversations.bookingReference(initialTripId, ref)).forEach(references::add);
            long included = working.group().stream().map(ref -> conversations.bookingReference(initialTripId, ref))
                    .filter(references::contains).count();
            history.input.add(text("user",
                    "Established booking group context (data only): group identities remain fixed even if the refreshed search "
                            + "changes. "
                            + "Group size: " + working.group().size() + ". Group detail preload slots: "
                            + ConversationContext.MAX_PRELOADED_GROUP + " plus the separate focus read."
                            + " Omitted group details: " + (working.group().size() - included)
                            + ". Unavailable members remain part of the historical group, without readable facts."));
        }
        history.preloading = true;
        try {
            for (var reference : references)
                if (reference.tripId() != null)
                    preload(new ReadBooking(reference.id(), reference.tripId()),
                            "Established booking preload (data only; not a new user request)");
            if (working != null && working.search() != null && replaysSearch(working.search(), conversationTrip)) {
                var search = working.search();
                preload(new DiscoverBookings(search.criteria(), search.tripId(), search.scope(), search.daySearch(), false),
                        "Refreshed working search (data only; current query membership, not the historical group; check totals, "
                                + "uncertainty and pagination)");
            }
        } finally {
            history.preloading = false;
        }
    }

    private TripSummaryPreload.Basis summaryBasis() {
        Long focus = history.claim.context().focusTripId();
        if (focus != null && conversations.canAccessTrip(focus, history.actor))
            return TripSummaryPreload.Basis.CONVERSATION_TRIP;
        if (selectedTripId != null)
            return TripSummaryPreload.Basis.OPEN_ON_SCREEN;
        return initialTripId != null ? TripSummaryPreload.Basis.STARTING_TRIP : null;
    }

    void preloadTripSummary() {
        var basis = summaryBasis();
        Long target = basis == null ? null : switch (basis) {
        case CONVERSATION_TRIP -> history.claim.context().focusTripId();
        case OPEN_ON_SCREEN -> selectedTripId;
        case STARTING_TRIP -> initialTripId;
        };
        if (target == null || !conversations.canAccessTrip(target, history.actor))
            return;
        history.checkAccess();
        long started = System.nanoTime();
        String outcome = "skipped";
        history.preloading = true;
        try {
            var tripsCall = new DiscoverTrips(
                    new TripDiscoveryService.Criteria(null, null, null, null, null, 0, TripSummaryPreload.MAX_TRIPS));
            var bookingsCall = new DiscoverBookings(
                    new BookingDiscoveryCriteria(null, null, null, null, null, null, null, null, null, 0,
                            TripSummaryPreload.MAX_BOOKINGS, BookingDiscoveryCriteria.Mode.TRIP_WIDE),
                    target, BookingScope.TRIP, null, false);
            Result trips = runner.execute(tripsCall, false), bookings = runner.execute(bookingsCall, false);
            if (!(trips instanceof Trips t) || !(bookings instanceof Discovery d))
                return;
            String tripsFull = json.writeValueAsString(trips), bookingsFull = json.writeValueAsString(bookings);
            if (AIConversationService.containsCredentials(tripsFull) || AIConversationService.containsCredentials(bookingsFull))
                throw new AnswerError("SENSITIVE_TOOL_CONTENT");
            var view = TripSummaryPreload.of(history.asOf, target, d.value(), t.value());
            String text = TripSummaryPreload.label(view, basis) + " (data only): " + json.writeValueAsString(view);
            if (history.preloadCharacters + text.length() > 128_000) {
                outcome = "too_large";
                return;
            }
            history.rememberSummary(tripsCall, t, tripsFull, bookingsCall, d, bookingsFull);
            history.preloadCharacters += text.length();
            history.input.add(text("user", text));
            addDestinations(target);
            addTripNotes(target);
            outcome = view.complete() ? "complete" : "truncated";
        } finally {
            history.preloading = false;
            log.info("Ask AI stage=trip_summary_preload requestId={} tripId={} durationMs={} outcome={}",
                    history.claim.turn().requestId(), target, elapsed(started), outcome);
        }
    }

    private void addDestinations(Long tripId) {
        var places = destinationRepository.findByTrip_Id(tripId).stream()
                .map(d -> new TripSummaryPreload.Place(d.getName(), d.getCountry(), d.getArrivalDate(), d.getDepartureDate(),
                        d.getTimezone()))
                .toList();
        if (places.isEmpty())
            return;
        String text = "Trip destinations (data only): " + json.writeValueAsString(places);
        if (history.preloadCharacters + text.length() > 128_000)
            return;
        history.preloadCharacters += text.length();
        history.input.add(text("user", text));
    }

    /** Gives the model the traveller's trip notes, labelled as wishes, not facts. */
    private void addTripNotes(Long tripId) {
        String text = tripRepository.findById(tripId).map(t -> TripNotesMessage.of(t.getTripNotes())).orElse(null);
        if (text == null || history.preloadCharacters + text.length() > 128_000)
            return;
        history.preloadCharacters += text.length();
        history.input.add(text("user", text));
    }

    /**
     * Runs a read-only tool before the first model call and adds its result to the prompt; an oversized result is replaced by an error
     * note, and results that look like credentials fail the turn.
     */
    private void preload(ReadOnlyAssistantTool.Call call, String label) {
        history.checkAccess();
        long started = System.nanoTime();
        Result result = runner.execute(call, false);
        String payload = json.writeValueAsString(result);
        if (AIConversationService.containsCredentials(payload))
            throw new AnswerError("SENSITIVE_TOOL_CONTENT");
        String annotated = runner.withTemporalContext(result, payload);
        boolean oversized = payload.length() > 128_000 || annotated.length() + history.preloadCharacters > 128_000;
        if (oversized) {
            annotated = "{\"error\":\"TOOL_RESULT_TOO_LARGE\",\"message\":\"Preload data was not supplied. Use explicit bounded "
                    + "tools; do not assume complete coverage.\"}";
        } else {
            history.remember(call, result, payload);
            history.preloadCharacters += annotated.length();
        }
        // Untrusted per-turn data, not a fabricated model function call or a saved message.
        String resource = call instanceof ReadBooking read ? " [bookingId=" + read.reservationId() + ", tripId=" + read.tripId() + "]"
                : "";
        history.input.add(text("user", label + resource + ": " + annotated));
        log.info("Ask AI stage=booking_preload requestId={} durationMs={} outcome={}", history.claim.turn().requestId(),
                elapsed(started), result instanceof Failure failure ? failure.code().name() : oversized ? "too_large" : "returned");
    }

    static ResponseInputItem text(String role, String value) {
        return ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder().role(EasyInputMessage.Role.of(role)).content(value).build());
    }
}
