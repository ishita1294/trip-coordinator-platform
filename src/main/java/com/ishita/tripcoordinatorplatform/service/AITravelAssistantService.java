package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.*;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.*;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.*;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.*;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.response.*;
import com.openai.models.responses.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.beans.factory.annotation.Autowired;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;

/** Handles user messages, runs authorized read-only tool requests and saves replies. Limits each turn
 * and keeps database transactions closed while waiting for OpenAI. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AITravelAssistantService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AITravelAssistantService.class);
    public static final int MAX_TOOL_CALLS = 6;
    private final CurrentUser current;
    private final AIConversationService conversations;
    private final AIConversationTurnService turns;
    private final AssistantReadOnlyTools tools;
    private final ObjectProvider<AssistantModel> model;
    private final JsonMapper json;
    private final boolean enabled;
    /** The step each question in progress has reached, shown to the user while they wait. */
    private final AssistantProgress progress;

    /** Where the trip's destinations are read from for the chat's opening summary; left empty in unit tests that do not need it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ishita.tripcoordinatorplatform.repository.DestinationRepository destinationRepository;

    /** Where a trip's own notes are read from; left empty in unit tests that do not need it. */
    @Autowired(required = false)
    private TripRepository tripRepository;

    /** Same as the full constructor with its own private progress tracker; kept for tests that do not look at progress. */
    public AITravelAssistantService(CurrentUser current, AIConversationService conversations, AIConversationTurnService turns,
            AssistantReadOnlyTools tools, ObjectProvider<AssistantModel> model, JsonMapper json, boolean enabled) {
        this(current, conversations, turns, tools, model, json, enabled, new AssistantProgress());
    }

    /** Creates the service with the conversation, turn, tool, model and progress helpers it needs. */
    @org.springframework.beans.factory.annotation.Autowired
    public AITravelAssistantService(CurrentUser current, AIConversationService conversations, AIConversationTurnService turns,
            AssistantReadOnlyTools tools, ObjectProvider<AssistantModel> model, JsonMapper json,
            @Value("${app.ai.assistant.enabled:false}") boolean enabled, AssistantProgress progress) {
        this.progress = progress;
        this.current = current;
        this.conversations = conversations;
        this.turns = turns;
        this.tools = tools;
        this.model = model;
        this.json = json.rebuild().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
        this.enabled = enabled;
    }

    /** Submits a user message with no selected trip and no device time zone. */
    public AIConversationTurnResponse submit(Long tripId, UUID conversationId, UUID requestId, String content) {
        return submit(tripId, conversationId, requestId, content, null);
    }

    /** Submits a user message with a selected trip but no device time zone. */
    public AIConversationTurnResponse submit(Long tripId, UUID conversationId, UUID requestId, String content, Long selectedTripId) {
        return submit(tripId, conversationId, requestId, content, selectedTripId, null);
    }

    /**
     * Submits a user message. Checks the user may use the conversation and that the assistant is on; a repeated request ID returns the
     * saved turn instead of calling the model again.
     */
    public AIConversationTurnResponse submit(Long tripId, UUID conversationId, UUID requestId, String content, Long selectedTripId,
            String deviceTimeZone) {
        Long actor = current.require().getId();
        conversations.authorize(tripId, conversationId, actor);
        if (!enabled || model.getIfAvailable() == null)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI assistant is disabled or unavailable.");
        var claim = turns.begin(tripId, conversationId, actor, requestId, content);
        if (!claim.execute()) {
            log.info("Ask AI stage=turn_reuse requestId={} modelCalls=0 status={}", requestId, claim.turn().status());
            return claim.turn();
        }
        try {
            var execution = new Execution(tripId, conversationId, actor, claim, selectedTripId, deviceTimeZone);
            return execution.run(content);
        } catch (RuntimeException failure) {
            String code = failure instanceof TurnFailure f ? f.code
                    : failure instanceof ResponseStatusException r && r.getStatusCode().value() == 404
                            ? "ACCESS_CHANGED"
                            : "MODEL_OR_TURN_FAILED";
            long failureStarted = System.nanoTime();
            try {
                turns.fail(tripId, conversationId, actor, requestId, code);
            } finally {
                log.info("Ask AI stage=failure_persistence requestId={} durationMs={} reason={}", requestId, elapsed(failureStarted), code);
            }
            // Check access again before returning the saved turn, including when membership was removed during generation.
            return turns.read(tripId, conversationId, actor, requestId);
        } finally {
            progress.finish(requestId);
        }
    }

    /**
     * The plain-words step a question is on ("Checking your bookings"), for the person who asked it. Empty when the question is
     * unknown, finished, expired or belongs to someone else, so a caller cannot tell those cases apart.
     */
    public Optional<String> stage(Long tripId, UUID conversationId, UUID requestId) {
        Long actor = current.require().getId();
        conversations.authorize(tripId, conversationId, actor);
        return progress.read(requestId, actor, conversationId);
    }

    /** Returns the stored turn for a request ID, for the person who asked it. */
    public AIConversationTurnResponse read(Long tripId, UUID id, UUID requestId) {
        return turns.read(tripId, id, current.require().getId(), requestId);
    }

    /**
     * Keeps one turn's tool calls and results in memory. Tool payloads are not saved to
     * conversation history.
     */
    private final class Execution {
        final Long tripId, actor;
        final Long initialTripId, selectedTripId;
        final UUID id;
        final AIConversationTurnService.Claim claim;
        final List<ResponseInputItem> input = new ArrayList<>();
        final Set<String> callIds = new HashSet<>();
        final Set<Long> identified = new LinkedHashSet<>();
        final Map<Long, Long> bookingTrips = new LinkedHashMap<>();
        final Set<Long> identifiedTrips = new LinkedHashSet<>();
        final Map<Long, BookingInformation> information = new LinkedHashMap<>();
        final Map<ReadOnlyAssistantTool.Call, String> successfulReads = new LinkedHashMap<>();
        final Instant deadline = Instant.now().plusSeconds(240);
        // createdAt is persisted once; retries and recovery retain this temporal reference.
        final Instant asOf;
        final String deviceTimeZone;
        PendingSearch pending;
        PendingTripSearch pendingTrips;
        int calls, modelCalls, preloadCharacters;
        boolean preloading;
        final Map<BookingSearch, Set<Long>> searchedGroups = new LinkedHashMap<>();
        final Map<DiscoverBookings, Integer> discoveryArguments = new LinkedHashMap<>();

        /** Starts one turn for the user and loads the saved context of the conversation. */
        Execution(Long tripId, UUID id, Long actor, AIConversationTurnService.Claim claim, Long selectedTripId, String deviceTimeZone) {
            this.tripId = tripId;
            this.id = id;
            this.actor = actor;
            this.claim = claim;
            pending = claim.context().pendingSearch();
            pendingTrips = claim.context().pendingTripSearch();
            asOf = claim.turn().createdAt();
            this.deviceTimeZone = BookingDaySearch.validTimeZone(deviceTimeZone);
            initialTripId = conversations.authorize(tripId, id, actor).tripId();
            if (pending != null && pending.scope() == BookingScope.TRIP) {
                Long target = pending.tripId() != null ? pending.tripId() : initialTripId;
                pending = conversations.canAccessTrip(target, actor)
                        ? new PendingSearch(pending.criteria(), pending.nextPage(), pending.previousTotalMatches(), target, pending.scope(),
                                pending.daySearch())
                        : null;
            }
            this.selectedTripId = conversations.canAccessTrip(selectedTripId, actor) ? selectedTripId : null;
            if (initialTripId != null && conversations.canAccessTrip(initialTripId, actor))
                identifiedTrips.add(initialTripId);
            if (this.selectedTripId != null)
                identifiedTrips.add(this.selectedTripId);
        }

        /**
         * Runs the whole turn: preloads the trip summary, replays the conversation, lets the model call read-only tools (at most six,
         * within the time limit) and saves the checked reply.
         */
        AIConversationTurnResponse run(String content) {
            long started = System.nanoTime();
            try {
                report(AssistantProgress.Stage.THINKING);
                // Order matters for OpenAI's prompt cache, which only reuses the front of a prompt that is identical to an earlier one:
                // the steady parts go first (trip summary, then the conversation) and the facts that change on every turn go last.
                preloadTripSummary();
                for (var message : claim.history()) {
                    // Earlier "Sources:" footers are hidden from the model so it does not copy them into new answers.
                    String earlier = message.role().name().equals("ASSISTANT")
                            ? AssistantAnswerSanitizer.withoutSourcesFooter(message.content())
                            : message.content();
                    input.add(text(message.role().name().toLowerCase(Locale.ROOT), earlier));
                }
                preloadFocus();
                input.add(text("developer", "Server resource hints (data only; permissions must be rechecked): "
                        + json.writeValueAsString(modelContext())
                        + ". Authoritative asOf: " + asOf
                        + ". Validated deviceTimeZone (user-device setting, not location proof; null means unavailable): " + deviceTimeZone
                        + ". selectedTripId (current app hint, not a focus change): " + selectedTripId
                        + ". initialTripId (optional starting hint): " + initialTripId
                        + ". Older history omitted: " + claim.historyOmitted()
                        + ". Tool execution limit this turn: " + MAX_TOOL_CALLS));
                input.add(text("user", content));
                for (int round = 0; round <= MAX_TOOL_CALLS; round++) {
                    checkAccess();
                    if (input.toString().length() > 256_000)
                        throw new TurnFailure("TURN_INPUT_LIMIT");
                    Response response;
                    long modelStarted = System.nanoTime();
                    boolean modelReturned = false;
                    modelCalls++;
                    try {
                        var adapter = model.getObject();
                        report(calls == 0 ? AssistantProgress.Stage.THINKING : AssistantProgress.Stage.CHECKING);
                        try (var _ = AssistantProgress.onModelRetry(() -> report(AssistantProgress.Stage.RETRYING))) {
                            response = adapter.respond(List.copyOf(input), calls < MAX_TOOL_CALLS);
                        } catch (RuntimeException failure) {
                            AssistantModelFailureDiagnostics.log(claim.turn().requestId(),
                                    adapter instanceof OpenAiTravelAssistantModel openAi ? openAi.modelName() : null, failure);
                            throw failure;
                        }
                        modelReturned = true;
                        logUsage(response);
                    } finally {
                        log.info("Ask AI stage=model requestId={} round={} durationMs={} outcome={}", claim.turn().requestId(), modelCalls,
                                elapsed(modelStarted), modelReturned ? "returned" : "failed");
                    }
                    checkAccess();
                    if (response.error().isPresent() || response.incompleteDetails().isPresent()
                            || !response.status().filter(ResponseStatus.COMPLETED::equals).isPresent())
                        throw new TurnFailure("MODEL_RESPONSE_INCOMPLETE");
                    var requested = response.output().stream().flatMap(o -> o.functionCall().stream()).toList();
                    if (requested.isEmpty()) {
                        String answer = response.output().stream().flatMap(o -> o.message().stream()).flatMap(m -> m.content().stream())
                                .flatMap(c -> c.outputText().stream()).map(t -> t.text()).collect(java.util.stream.Collectors.joining());
                        return complete(parse(answer, Reply.class));
                    }
                    if (calls >= MAX_TOOL_CALLS || requested.size() > MAX_TOOL_CALLS - calls)
                        return budgetReached();
                    // OpenAI needs these response items to continue after a tool call. Keep them in memory only.
                    for (var item : response.output()) {
                        if (item.functionCall().isPresent())
                            input.add(ResponseInputItem.ofFunctionCall(item.functionCall().get()));
                        else if (item.reasoning().isPresent())
                            input.add(ResponseInputItem.ofReasoning(item.reasoning().get()));
                        else if (item.message().isPresent())
                            input.add(ResponseInputItem.ofResponseOutputMessage(item.message().get()));
                        else
                            throw new TurnFailure("UNSUPPORTED_MODEL_OUTPUT");
                    }
                    for (var function : requested) {
                        if (function.callId().isBlank() || !callIds.add(function.callId()))
                            throw new TurnFailure("INVALID_TOOL_CALL_ID");
                        calls++;
                        Result result;
                        ReadOnlyAssistantTool.Call call = null;
                        try {
                            call = arguments(function);
                            report(AssistantProgress.Stage.CHECKING);
                            result = executeTool(call, false);
                        } catch (BookingDaySearch.TimeZoneRequired missing) {
                            result = new Failure(ReadOnlyAssistantTool.Error.INVALID_ARGUMENT,
                                    "A valid IANA timezone is required for this day search. Ask the user which timezone to use; do not "
                                            + "assume one.");
                        } catch (IllegalArgumentException invalid) {
                            result = new Failure(ReadOnlyAssistantTool.Error.INVALID_ARGUMENT,
                                    "Unsupported tool or invalid structured arguments.");
                        }
                        String payload = json.writeValueAsString(result);
                        if (payload.length() > 128_000)
                            payload = "{\"error\":\"TOOL_RESULT_TOO_LARGE\",\"message\":\"No content returned. Narrow the request or use "
                                    + "a smaller discovery page.\"}";
                        else {
                            if (AIConversationService.containsCredentials(payload))
                                throw new TurnFailure("SENSITIVE_TOOL_CONTENT");
                            // Revalidate the original data; temporal annotations are model-only.
                            remember(call, result, payload);
                            payload = withTemporalContext(result, payload);
                            if (payload.length() > 128_000)
                                payload = "{\"error\":\"TOOL_RESULT_TOO_LARGE\",\"message\":\"Narrow the request or use a smaller "
                                        + "discovery page.\"}";
                        }
                        input.add(ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
                                .callId(function.callId()).output(payload).build()));
                    }
                }
                return budgetReached();
            } finally {
                log.info("Ask AI stage=turn_execution requestId={} durationMs={} modelCalls={} toolCalls={}", claim.turn().requestId(),
                        elapsed(started), modelCalls, calls);
            }
        }

        /** Tells the waiting user which step this question has reached (a short friendly phrase only, never any content). */
        private void report(AssistantProgress.Stage stage) {
            progress.report(claim.turn().requestId(), actor, id, stage);
        }

        /** Builds the context sent to the model; a saved search on a trip the user can no longer access is left out. */
        private ConversationContext modelContext() {
            var context = claim.context();
            var working = context.workingSet();
            if (working != null && working.search() != null && working.search().tripId() != null
                    && !conversations.canAccessTrip(working.search().tripId(), actor))
                working = new WorkingSet(working.group(), null);
            // Retain historical identities, but do not send a revoked trip's saved query text to the model.
            return new ConversationContext(context.version(), context.focus(), context.discussed(), pending, context.focusTripId(),
                    context.discussedTripIds(), pendingTrips, context.historyAfterSequence(), working);
        }

        /**
         * True when a carried-over booking should be read again this turn. While the conversation is about one trip, only that
         * trip's bookings are; with no trip focus (for example after the user asked about all trips) every trip's are, so a
         * follow-up such as "what time is the first one?" still needs no extra lookup.
         */
        private boolean belongsToConversationScope(Long bookingTripId, Long conversationTrip) {
            return conversationTrip == null || bookingTripId == null || conversationTrip.equals(bookingTripId);
        }

        /**
         * True when the saved search should be run again this turn. A search over all trips is replayed only when the conversation
         * has no trip focus; a single-trip search is replayed unless the conversation has since moved to a different trip.
         */
        private boolean replaysSearch(BookingSearch search, Long conversationTrip) {
            if (conversationTrip == null)
                return true;
            if (search.scope() == BookingScope.ALL_ACCESSIBLE_TRIPS)
                return false;
            return search.tripId() == null || conversationTrip.equals(search.tripId());
        }

        /** Refreshes the explicit focus/group and its query; it never chooses a group from search results. */
        private void preloadFocus() {
            var references = new LinkedHashSet<ResourceReference>();
            var focus = claim.context().focus();
            if (focus != null && focus.type() == ResourceType.BOOKING)
                references.add(conversations.bookingReference(initialTripId, focus));
            var working = claim.context().workingSet();
            Long conversationTrip = claim.context().focusTripId();
            if (working != null) {
                working.group().stream().filter(ref -> belongsToConversationScope(ref.tripId(), conversationTrip))
                        .limit(ConversationContext.MAX_PRELOADED_GROUP)
                        .map(ref -> conversations.bookingReference(initialTripId, ref)).forEach(references::add);
                long included = working.group().stream().map(ref -> conversations.bookingReference(initialTripId, ref))
                        .filter(references::contains).count();
                input.add(text("user",
                        "Established booking group context (data only): group identities remain fixed even if the refreshed search "
                                + "changes. "
                                + "Group size: " + working.group().size() + ". Group detail preload slots: "
                                + ConversationContext.MAX_PRELOADED_GROUP + " plus the separate focus read."
                                + " Omitted group details: " + (working.group().size() - included)
                                + ". Unavailable members remain part of the historical group, without readable facts."));
            }
            preloading = true;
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
                preloading = false;
            }
        }

        /**
         * Chooses which trip to summarise: the trip the conversation is about wins (for example after the user switched to
         * another trip by naming it), then the trip open on screen, then the trip the chat started from. Returns null when
         * the conversation has no usable trip context at all.
         */
        private TripSummaryPreload.Basis summaryBasis() {
            Long focus = claim.context().focusTripId();
            if (focus != null && conversations.canAccessTrip(focus, actor))
                return TripSummaryPreload.Basis.CONVERSATION_TRIP;
            if (selectedTripId != null)
                return TripSummaryPreload.Basis.OPEN_ON_SCREEN;
            return initialTripId != null ? TripSummaryPreload.Basis.STARTING_TRIP : null;
        }

        /**
         * Supplies the compact bookings of the trip in scope (see summaryBasis) and the accessible trip list so common
         * questions need no lookup. Both reads run as the user, are rechecked before the reply is saved and do not
         * touch pending searches, the working set or focus. The log line names the trip that was summarised so slow or
         * odd turns can be traced to it.
         */
        private void preloadTripSummary() {
            var basis = summaryBasis();
            Long target = basis == null ? null : switch (basis) {
            case CONVERSATION_TRIP -> claim.context().focusTripId();
            case OPEN_ON_SCREEN -> selectedTripId;
            case STARTING_TRIP -> initialTripId;
            };
            if (target == null || !conversations.canAccessTrip(target, actor))
                return;
            checkAccess();
            long started = System.nanoTime();
            String outcome = "skipped";
            preloading = true;
            try {
                var tripsCall = new DiscoverTrips(
                        new TripDiscoveryService.Criteria(null, null, null, null, null, 0, TripSummaryPreload.MAX_TRIPS));
                var bookingsCall = new DiscoverBookings(
                        new BookingDiscoveryCriteria(null, null, null, null, null, null, null, null, null, 0,
                                TripSummaryPreload.MAX_BOOKINGS, BookingDiscoveryCriteria.Mode.TRIP_WIDE),
                        target, BookingScope.TRIP);
                Result trips = executeTool(tripsCall, false), bookings = executeTool(bookingsCall, false);
                if (!(trips instanceof Trips t) || !(bookings instanceof Discovery d))
                    return;
                String tripsFull = json.writeValueAsString(trips), bookingsFull = json.writeValueAsString(bookings);
                if (AIConversationService.containsCredentials(tripsFull) || AIConversationService.containsCredentials(bookingsFull))
                    throw new TurnFailure("SENSITIVE_TOOL_CONTENT");
                var view = TripSummaryPreload.of(asOf, target, d.value(), t.value());
                String text = TripSummaryPreload.label(view, basis) + " (data only): " + json.writeValueAsString(view);
                if (preloadCharacters + text.length() > 128_000) {
                    outcome = "too_large";
                    return;
                }
                rememberSummary(tripsCall, t, tripsFull, bookingsCall, d, bookingsFull);
                preloadCharacters += text.length();
                input.add(text("user", text));
                addDestinations(target);
                addTripNotes(target);
                outcome = view.complete() ? "complete" : "truncated";
            } finally {
                preloading = false;
                log.info("Ask AI stage=trip_summary_preload requestId={} tripId={} durationMs={} outcome={}", claim.turn().requestId(),
                        target, elapsed(started), outcome);
            }
        }

        /** Tells the model which destinations (city, country, dates, time zone) the trip lists, so it can answer "where are we going". */
        private void addDestinations(Long tripId) {
            if (destinationRepository == null)
                return;
            var places = destinationRepository.findByTrip_Id(tripId).stream()
                    .map(d -> new TripSummaryPreload.Place(d.getName(), d.getCountry(), d.getArrivalDate(), d.getDepartureDate(),
                            d.getTimezone()))
                    .toList();
            if (places.isEmpty())
                return;
            String text = "Trip destinations (data only): " + json.writeValueAsString(places);
            if (preloadCharacters + text.length() > 128_000)
                return;
            preloadCharacters += text.length();
            input.add(text("user", text));
        }

        /**
         * Shows the model the traveller's own notes for the trip, labelled as wishes and not facts. Nothing is added when
         * the trip has no notes, so the prompt stays exactly as it was.
         */
        private void addTripNotes(Long tripId) {
            if (tripRepository == null)
                return;
            String text = tripRepository.findById(tripId).map(t -> TripNotesMessage.of(t.getTripNotes())).orElse(null);
            if (text == null || preloadCharacters + text.length() > 128_000)
                return;
            preloadCharacters += text.length();
            input.add(text("user", text));
        }

        /**
         * Records what the trip summary showed (which trips and bookings the model has now seen) so replies can cite them
         * and the server can recheck them before saving. It deliberately leaves searches and focus untouched.
         */
        private void rememberSummary(DiscoverTrips tripsCall, Trips trips, String tripsFull, DiscoverBookings bookingsCall,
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

        /**
         * Runs a read-only tool before the first model call and adds its result to the prompt; an oversized result is replaced by an error
         * note, and results that look like credentials fail the turn.
         */
        private void preload(ReadOnlyAssistantTool.Call call, String label) {
            checkAccess();
            long started = System.nanoTime();
            Result result = executeTool(call, false);
            String payload = json.writeValueAsString(result);
            if (AIConversationService.containsCredentials(payload))
                throw new TurnFailure("SENSITIVE_TOOL_CONTENT");
            String annotated = withTemporalContext(result, payload);
            boolean oversized = payload.length() > 128_000 || annotated.length() + preloadCharacters > 128_000;
            if (oversized) {
                annotated = "{\"error\":\"TOOL_RESULT_TOO_LARGE\",\"message\":\"Preload data was not supplied. Use explicit bounded "
                        + "tools; do not assume complete coverage.\"}";
            } else {
                remember(call, result, payload);
                preloadCharacters += annotated.length();
            }
            // Untrusted per-turn data, not a fabricated model function call or a saved message.
            String resource = call instanceof ReadBooking read ? " [bookingId=" + read.reservationId() + ", tripId=" + read.tripId() + "]"
                    : "";
            input.add(text("user", label + resource + ": " + annotated));
            log.info("Ask AI stage=booking_preload requestId={} durationMs={} outcome={}", claim.turn().requestId(), elapsed(started),
                    result instanceof Failure failure ? failure.code().name() : oversized ? "too_large" : "returned");
        }

        /** Adds to a tool result, for each booking, what the booking's time means relative to when the question was asked. */
        private String withTemporalContext(Result result, String payload) {
            var timing = new LinkedHashMap<Long, BookingTemporalContext>();
            if (result instanceof Discovery discovery)
                for (var candidate : discovery.value().candidates())
                    timing.put(candidate.reservationId(), BookingTemporalContext.derive(asOf, candidate.type(), candidate.start(),
                            candidate.end(), candidate.timeZone()));
            if (result instanceof Information information && information.value().current() != null) {
                var booking = information.value().current();
                timing.put(information.value().reservationId(),
                        BookingTemporalContext.derive(asOf, booking.type(), booking.start(), booking.end(), booking.timeZone()));
            }
            if (timing.isEmpty())
                return payload;
            var node = (tools.jackson.databind.node.ObjectNode) json.readTree(payload);
            node.set("temporalContext", json.valueToTree(timing));
            PastBookingStatus.mark(node, PastBookingStatus.pastIds(timing));
            return json.writeValueAsString(node);
        }

        /** Runs one read-only tool and logs which tool ran, how long it took and the outcome. */
        private Result executeTool(ReadOnlyAssistantTool.Call call, boolean revalidation) {
            long started = System.nanoTime();
            Result result = null;
            String operation = call instanceof DiscoverTrips ? "findTrips"
                    : call instanceof DiscoverBookings ? "findBookings" : "getBookingInformation";
            try {
                return result = tools.execute(tripId, id, call);
            } finally {
                log.info("Ask AI stage={} operation={} requestId={} durationMs={} outcome={}", revalidation ? "revalidation_read" : "tool",
                        operation, claim.turn().requestId(), elapsed(started),
                        result == null ? "failed" : result instanceof Failure failure ? failure.code().name() : "returned");
                if (call instanceof DiscoverBookings search)
                    logDiscovery(search, result, revalidation, elapsed(started));
            }
        }

        private void logDiscovery(DiscoverBookings search, Result result, boolean revalidation, long durationMs) {
            // Keep argument values only in this turn's memory. Log field names and counters, never values or hashes.
            try {
                var c = search.criteria();
                var normalized = c == null ? null
                        : new BookingDiscoveryCriteria(c.reservationId(), normalizedFilter(c.bookingReference()),
                                normalizedFilter(c.name()), normalizedFilter(c.provider()), c.type(), c.date(), c.fromDate(), c.toDate(),
                                c.contextReservationId(), c.page(), c.pageSize(), c.mode());
                var key = new DiscoverBookings(normalized,
                        search.tripId() == null && search.scope() == BookingScope.TRIP ? tripId : search.tripId(),
                        search.scope(), search.daySearch(), search.includeDetails());
                Integer previous = discoveryArguments.get(key);
                if (!revalidation && previous == null)
                    discoveryArguments.put(key, discoveryArguments.size() + 1);
                var filters = new ArrayList<String>();
                if (c != null) {
                    if (c.reservationId() != null)
                        filters.add("reservationId");
                    if (normalizedFilter(c.bookingReference()) != null)
                        filters.add("bookingReference");
                    if (normalizedFilter(c.name()) != null)
                        filters.add("name");
                    if (normalizedFilter(c.provider()) != null)
                        filters.add("provider");
                    if (c.type() != null)
                        filters.add("type");
                    if (c.date() != null)
                        filters.add("date");
                    if (c.fromDate() != null)
                        filters.add("fromDate");
                    if (c.toDate() != null)
                        filters.add("toDate");
                    if (c.contextReservationId() != null)
                        filters.add("contextReservationId");
                }
                if (search.daySearch() != null)
                    filters.add("daySearch");
                Discovery discovery = result instanceof Discovery d ? d : null;
                long succeeded = discovery == null ? 0 : discovery.details().stream().filter(d -> d.information() != null).count();
                long failed = discovery == null ? 0 : discovery.details().stream().filter(d -> d.failure() != null).count();
                int returned = discovery == null ? 0 : discovery.value().candidates().size();
                String enrichment = !search.includeDetails() ? "NOT_REQUESTED"
                        : discovery == null ? "FAILED"
                                : returned == 0 ? "EMPTY"
                                        : succeeded == returned ? "COMPLETE"
                                                : failed == returned ? "FAILED" : succeeded + failed < returned ? "INCOMPLETE" : "PARTIAL";
                var detailFailures = discovery == null ? List.of()
                        : discovery.details().stream().filter(d -> d.failure() != null)
                                .map(d -> d.failure().code().name()).distinct().sorted().toList();
                log.info(
                        "Ask AI stage=discovery_summary requestId={} round={} phase={} scope={} mode={} filters={} page={} pageSize={} "
                                + "includeDetails={} resultStatus={} nameMatching={} totalMatches={} returnedCount={} hasMore={} "
                                + "enrichment={} detailsSucceeded={} detailsFailed={} detailFailureCategories={} normalizedRepeat={} "
                                + "repeatOfSearch={} durationMs={}",
                        claim.turn().requestId(), modelCalls, revalidation ? "revalidation" : preloading ? "preload" : "tool",
                        search.scope(),
                        c == null ? null : c.mode(), filters, c == null ? null : c.page(), c == null ? null : c.pageSize(),
                        search.includeDetails(),
                        discovery != null ? discovery.value().status() : result instanceof Failure f ? f.code() : "EXECUTION_FAILED",
                        discovery == null ? null
                                : discovery.value().nameMatching() != null ? discovery.value().nameMatching()
                                        : c != null && normalizedFilter(c.name()) != null ? "LITERAL" : "NOT_APPLICABLE",
                        discovery == null ? null : discovery.value().totalMatches(), returned,
                        discovery == null ? null : discovery.value().hasMoreCandidates(),
                        enrichment, succeeded, failed, detailFailures, previous != null, previous, durationMs);
            } catch (RuntimeException ignored) {
                /* Optional diagnostics must not change execution or failure handling. */}
        }

        /** Trims and lower-cases a filter text; blank becomes null. */
        private String normalizedFilter(String value) {
            return value == null || value.isBlank() ? null : value.strip().toLowerCase(Locale.ROOT);
        }

        /**
         * Writes one log line per model call with the tokens used, how many were served from OpenAI's prompt cache, the speed tier
         * OpenAI actually used (which can differ from the one asked for) and any cache explanation OpenAI returned. Why: slow
         * answers are mostly OpenAI time, so we need to see tier and cache behaviour in production, not only locally.
         */
        private void logUsage(Response response) {
            // Optional telemetry must never change a turn's success/failure behavior.
            try {
                response.usage().ifPresent(usage -> log.info(
                        "Ask AI usage requestId={} round={} model={} serviceTier={} inputTokens={} cachedInputTokens={} outputTokens={} "
                                + "reasoningTokens={} cacheDiagnostics={}",
                        claim.turn().requestId(), modelCalls, response.model(),
                        response.serviceTier().map(Response.ServiceTier::asString).orElse("not-reported"), usage.inputTokens(),
                        usage.inputTokensDetails().cachedTokens(), usage.outputTokens(), usage.outputTokensDetails().reasoningTokens(),
                        response.promptCacheDiagnostics().map(Object::toString).orElse("none")));
            } catch (RuntimeException unavailable) {
                log.info("Ask AI usage requestId={} round={} available=false", claim.turn().requestId(), modelCalls);
            }
        }

        /** Reads the model's tool call into one of the allowed read-only tool calls; oversized or malformed arguments are refused. */
        private ReadOnlyAssistantTool.Call arguments(ResponseFunctionToolCall call) {
            if (call.arguments() == null || call.arguments().length() > 20_000)
                throw new IllegalArgumentException("Invalid tool argument size");
            try {
                return switch (call.name()) {
                case "findTrips" -> new DiscoverTrips(parse(call.arguments(), TripDiscoveryService.Criteria.class));
                case "findBookings" -> {
                    var node = json.readTree(call.arguments());
                    if (!(node instanceof tools.jackson.databind.node.ObjectNode object))
                        throw new IllegalArgumentException("Expected object");
                    var target = object.remove("tripId");
                    Long trip = target == null || target.isNull() ? null : parse(target.toString(), Long.class);
                    var scopeNode = object.remove("scope");
                    BookingScope scope = scopeNode == null || scopeNode.isNull() ? BookingScope.TRIP
                            : parse(scopeNode.toString(), BookingScope.class);
                    var dayNode = object.remove("daySearch");
                    BookingDaySearch day = dayNode == null || dayNode.isNull() ? null
                            : parse(dayNode.toString(), BookingDaySearch.class).resolve(asOf, deviceTimeZone);
                    var detailsNode = object.remove("includeDetails");
                    if (detailsNode != null && !detailsNode.isNull() && !detailsNode.isBoolean())
                        throw new IllegalArgumentException("includeDetails must be boolean");
                    boolean details = detailsNode != null && detailsNode.isBoolean() && detailsNode.asBoolean();
                    flattenGroup(object, "dates");
                    flattenGroup(object, "advanced");
                    yield new DiscoverBookings(parse(object.toString(), BookingDiscoveryCriteria.class), trip, scope, day, details);
                }
                case "getBookingInformation" -> parse(call.arguments(), ReadBooking.class);
                default -> throw new IllegalArgumentException("Unsupported tool");
                };
            } catch (BookingDaySearch.TimeZoneRequired missing) {
                throw missing;
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("Invalid structured arguments");
            }
        }

        /** Moves a null-by-default argument group's fields up to the flat search criteria; duplicates are invalid. */
        private void flattenGroup(tools.jackson.databind.node.ObjectNode object, String group) {
            var node = object.remove(group);
            if (node == null || node.isNull())
                return;
            if (!(node instanceof tools.jackson.databind.node.ObjectNode fields))
                throw new IllegalArgumentException("Expected object");
            for (var name : fields.propertyNames()) {
                if (object.has(name))
                    throw new IllegalArgumentException("Duplicate argument");
                object.set(name, fields.get(name));
            }
        }

        /** Keeps a successful tool result for later rechecking and tracks whether a search still has more pages. */
        private void remember(ReadOnlyAssistantTool.Call call, Result result, String serialized) {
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
                                .collect(java.util.stream.Collectors.toSet()));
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
            }
        }

        /** Logs why a reply named an unknown trip (without trip text) and returns the failure for it. */
        private TurnFailure invalidTripReference(String reason, Reply reply, Set<Long> knownTrips) {
            log.info(
                    "Ask AI stage=reply_trip_validation requestId={} reason={} discussedTripsKnown={} tripFocusSet={} focusTripPresent={} "
                            + "focusTripKnown={}",
                    claim.turn().requestId(), reason, knownTrips.containsAll(reply.discussedTripIds()),
                    reply.tripFocusAction() == FocusAction.SET, reply.focusTripId() != null,
                    reply.focusTripId() != null && knownTrips.contains(reply.focusTripId()));
            return new TurnFailure("INVALID_TRIP_REFERENCE");
        }

        /**
         * Checks the model's reply (non-empty, size limits, known trips and bookings), rechecks that the data it used and the user's
         * access are unchanged, and saves it as the turn's answer.
         */
        private AIConversationTurnResponse complete(Reply reply) {
            long started = System.nanoTime();
            boolean saved = false;
            try {
                if (reply == null || reply.answer() == null || reply.answer().isBlank() || reply.answer().length() > 14000
                        || reply.focusAction() == null || reply.discussedReservationIds() == null
                        || reply.discussedReservationIds().size() > 20
                        || reply.sources() == null || reply.sources().size() > 20 || reply.discussedTripIds().size() > 20)
                    throw new TurnFailure("INVALID_ASSISTANT_REPLY");
                // Recheck successful reads before returning the answer. Discard the reply if data or permissions changed.
                for (var read : successfulReads.entrySet()) {
                    checkAccess();
                    if (!read.getValue().equals(json.writeValueAsString(executeTool(read.getKey(), true))))
                        throw new TurnFailure("BOOKING_STATE_CHANGED");
                }
                var known = new LinkedHashSet<Long>(identified);
                for (var r : claim.context().discussed())
                    known.add(r.id());
                if (claim.context().focus() != null)
                    known.add(claim.context().focus().id());
                if (claim.context().workingSet() != null)
                    claim.context().workingSet().group().forEach(ref -> known.add(ref.id()));
                if (!known.containsAll(reply.discussedReservationIds()))
                    throw new TurnFailure("INVALID_CONTEXT_REFERENCE");
                var priorReferences = new LinkedHashMap<Long, ResourceReference>();
                if (claim.context().workingSet() != null)
                    for (var ref : claim.context().workingSet().group())
                        priorReferences.put(ref.id(), conversations.bookingReference(initialTripId, ref));
                for (var reference : claim.context().discussed())
                    priorReferences.put(reference.id(), conversations.bookingReference(initialTripId, reference));
                if (claim.context().focus() != null)
                    priorReferences.put(claim.context().focus().id(),
                            conversations.bookingReference(initialTripId, claim.context().focus()));
                bookingTrips.forEach(
                        (booking, target) -> priorReferences.put(booking, new ResourceReference(ResourceType.BOOKING, booking, target)));
                var focus = claim.context().focus() == null ? null : priorReferences.get(claim.context().focus().id());
                if (reply.focusAction() == FocusAction.SET) {
                    if (reply.focusReservationId() == null || !known.contains(reply.focusReservationId()))
                        throw new TurnFailure("INVALID_CONTEXT_REFERENCE");
                    focus = priorReferences.get(reply.focusReservationId());
                } else {
                    if (reply.focusReservationId() != null)
                        throw new TurnFailure("INVALID_CONTEXT_REFERENCE");
                    if (reply.focusAction() == FocusAction.CLEAR)
                        focus = null;
                }
                var discussed = new LinkedHashSet<ResourceReference>();
                for (var ref : claim.context().discussed())
                    discussed.add(priorReferences.get(ref.id()));
                for (Long booking : reply.discussedReservationIds()) {
                    var ref = priorReferences.get(booking);
                    discussed.remove(ref);
                    discussed.add(ref);
                }
                if (focus != null) {
                    discussed.remove(focus);
                    discussed.add(focus);
                }
                while (discussed.size() > 20)
                    discussed.remove(discussed.getFirst());
                var knownTrips = new LinkedHashSet<Long>(identifiedTrips);
                knownTrips.addAll(claim.context().discussedTripIds());
                if (claim.context().focusTripId() != null)
                    knownTrips.add(claim.context().focusTripId());
                if (!knownTrips.containsAll(reply.discussedTripIds()))
                    throw invalidTripReference("DISCUSSED_TRIP_NOT_KNOWN", reply, knownTrips);
                Long tripFocus = claim.context().focusTripId();
                if (reply.tripFocusAction() == FocusAction.SET) {
                    if (reply.focusTripId() == null || !knownTrips.contains(reply.focusTripId()))
                        throw invalidTripReference("SET_TRIP_FOCUS_NOT_KNOWN", reply, knownTrips);
                    tripFocus = reply.focusTripId();
                } else {
                    // A trip given without SET is a harmless slip: keep the old focus and answer, rather than failing the turn.
                    if (reply.focusTripId() != null)
                        log.info("Ask AI stage=reply_trip_validation requestId={} reason=TRIP_FOCUS_WITHOUT_SET outcome=ignored",
                                claim.turn().requestId());
                    if (reply.tripFocusAction() == FocusAction.CLEAR)
                        tripFocus = null;
                }
                var discussedTrips = new LinkedHashSet<Long>(claim.context().discussedTripIds());
                discussedTrips.addAll(reply.discussedTripIds());
                if (tripFocus != null)
                    discussedTrips.add(tripFocus);
                discussedTrips.removeIf(t -> !conversations.canAccessTrip(t, actor));
                if (tripFocus != null && !conversations.canAccessTrip(tripFocus, actor))
                    tripFocus = null;
                while (discussedTrips.size() > 20)
                    discussedTrips.remove(discussedTrips.getFirst());
                var working = workingSet(reply, priorReferences);
                var context = new ConversationContext(1, focus, List.copyOf(discussed), pending, tripFocus, List.copyOf(discussedTrips),
                        pendingTrips, claim.context().historyAfterSequence(), working);
                var unavailable = new HashSet<Long>();
                for (var ref : conversations.authorize(tripId, id, actor).references())
                    if (ref.reference().type() == ResourceType.BOOKING
                            && ref.availability() == AIConversationResponse.Availability.UNAVAILABLE
                            && !identified.contains(ref.reference().id()))
                        unavailable.add(ref.reference().id());
                information.forEach((booking, value) -> {
                    if (value.presence() == BookingInformation.Presence.RESERVATION_DELETED)
                        unavailable.add(booking);
                });
                if (!unavailable.isEmpty())
                    context = new ConversationContext(1, focus != null && unavailable.contains(focus.id()) ? null : focus,
                            discussed.stream().filter(r -> !unavailable.contains(r.id())).toList(), pending, tripFocus,
                            List.copyOf(discussedTrips), pendingTrips, claim.context().historyAfterSequence(), working);
                // The server builds the "Sources:" footer itself; anything the model wrote of that kind is removed first.
                String answer = AssistantAnswerSanitizer.clean(reply.answer());
                if (answer == null)
                    throw new TurnFailure("INVALID_ANSWER_TEXT");
                var citations = new LinkedHashSet<String>();
                for (var source : reply.sources()) {
                    if (source == null || source.kind() == null || !identified.contains(source.reservationId()))
                        throw new TurnFailure("INVALID_SOURCE_REFERENCE");
                    var info = information.get(source.reservationId());
                    String citation = "Booking #" + source.reservationId();
                    if (source.kind() != SourceKind.CURRENT_BOOKING) {
                        if (info == null || info.source().status() != BookingInformation.SourceStatus.AVAILABLE
                                || info.source().details() == null)
                            throw new TurnFailure("INVALID_SOURCE_REFERENCE");
                        var details = info.source().details();
                        if (source.kind() == SourceKind.ACCEPTED_CORRECTION && details.acceptedReviews().isEmpty())
                            throw new TurnFailure("INVALID_SOURCE_REFERENCE");
                        citation += " — "
                                + (source.kind() == SourceKind.ORIGINAL_DOCUMENT ? "original document #" : "accepted review of document #")
                                + details.documentId() + ", booking " + (details.bookingIndex() + 1);
                    } else {
                        if (info != null && info.current() == null)
                            throw new TurnFailure("INVALID_SOURCE_REFERENCE");
                        citation += " — current saved booking";
                    }
                    citations.add(citation);
                }
                if (!citations.isEmpty())
                    answer += "\n\nSources: " + String.join("; ", citations) + ".";
                checkAccess();
                long persistenceStarted = System.nanoTime();
                try {
                    var result = turns.finish(tripId, id, actor, claim.turn().requestId(), answer, context);
                    saved = true;
                    return result;
                } finally {
                    log.info("Ask AI stage=persistence requestId={} durationMs={} outcome={}", claim.turn().requestId(),
                            elapsed(persistenceStarted), saved ? "saved" : "failed");
                }
            } finally {
                log.info("Ask AI stage=finalization requestId={} durationMs={} outcome={}", claim.turn().requestId(), elapsed(started),
                        saved ? "saved" : "failed");
            }
        }

        /** Works out the working set of bookings for the next turn: keep, clear or replace the previous one as the reply asks. */
        private WorkingSet workingSet(Reply reply, Map<Long, ResourceReference> references) {
            var previous = claim.context().workingSet();
            List<ResourceReference> group;
            if (reply.groupAction() == FocusAction.KEEP)
                group = previous == null ? List.of() : previous.group();
            else if (reply.groupAction() == FocusAction.CLEAR)
                group = List.of();
            else if (reply.groupAction() == FocusAction.SET) {
                if (reply.discussedReservationIds().isEmpty())
                    throw new TurnFailure("INVALID_CONTEXT_REFERENCE");
                group = reply.discussedReservationIds().stream().distinct().map(references::get).toList();
            } else if (!reply.discussedReservationIds().isEmpty()) {
                group = reply.discussedReservationIds().stream().distinct().map(references::get).toList();
                // A partial read/answer must not shrink an established group, including after revocation.
                if (previous != null && searchedGroups.isEmpty() && reply.focusAction() != FocusAction.SET
                        && previous.group().containsAll(group))
                    group = previous.group();
            } else if (reply.focusAction() == FocusAction.SET)
                group = List.of(references.get(reply.focusReservationId()));
            else if (!searchedGroups.isEmpty() || reply.focusAction() == FocusAction.CLEAR
                    || reply.tripFocusAction() == FocusAction.SET && !Objects.equals(reply.focusTripId(), claim.context().focusTripId()))
                group = List.of();
            else
                group = previous == null ? List.of() : previous.group();
            BookingSearch search = null;
            if (!searchedGroups.isEmpty()) {
                var ids = group.stream().map(ResourceReference::id).toList();
                // A group combined from unrelated searches has no single authoritative query descriptor.
                for (var entry : searchedGroups.entrySet())
                    if (searchedGroups.size() == 1 || entry.getValue().containsAll(ids))
                        search = entry.getKey();
            } else if (previous != null && previous.group().containsAll(group) && reply.focusAction() != FocusAction.CLEAR
                    && reply.groupAction() != FocusAction.CLEAR
                    && !(reply.tripFocusAction() == FocusAction.SET && !Objects.equals(reply.focusTripId(), claim.context().focusTripId())))
                search = previous.search();
            return group.isEmpty() && search == null ? null : new WorkingSet(group, search);
        }

        /** The reply used when the turn hits its read limit: says so and gives the next page of any unfinished search. */
        private AIConversationTurnResponse budgetReached() {
            String message = "This turn reached its read limit. I haven't completed the remaining checks. You can ask me to continue.";
            if (pending != null)
                message += " The last booking search has more results; its next page is " + pending.nextPage() + " (zero-based).";
            if (pendingTrips != null)
                message += " The last trip search has more results; its next page is " + pendingTrips.nextPage() + " (zero-based).";
            return complete(new Reply(message, FocusAction.KEEP, null, List.of(), List.of()));
        }

        /** Stops the turn when its time limit has passed or the turn is no longer active. */
        private void checkAccess() {
            if (!Instant.now().isBefore(deadline))
                throw new TurnFailure("TURN_TIME_LIMIT");
            turns.requireActive(tripId, id, actor, claim.turn().requestId());
        }
    }

    /**
     * Reads JSON into the given type strictly: no unknown or duplicate fields, no trailing text, no nulls for numbers, and at most 20,000
     * characters.
     */
    private <T> T parse(String value, Class<T> type) {
        if (value == null || value.length() > 20_000)
            throw new IllegalArgumentException("Invalid response size");
        return json.readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(value);
    }

    /** True when two trip searches differ only by page. */
    private boolean sameTripSearch(TripDiscoveryService.Criteria a, TripDiscoveryService.Criteria b) {
        return new TripDiscoveryService.Criteria(a.tripId(), a.name(), a.date(), a.fromDate(), a.toDate(), 0, a.pageSize())
                .equals(new TripDiscoveryService.Criteria(b.tripId(), b.name(), b.date(), b.fromDate(), b.toDate(), 0, b.pageSize()));
    }

    /** True when two booking searches differ only by page. */
    private boolean sameSearch(BookingDiscoveryCriteria a, BookingDiscoveryCriteria b) {
        // Pages belong to the same search only when their mode, filters and page size match.
        return new BookingDiscoveryCriteria(a.reservationId(), a.bookingReference(), a.name(), a.provider(), a.type(), a.date(),
                a.fromDate(), a.toDate(), a.contextReservationId(), 0, a.pageSize(), a.mode())
                .equals(new BookingDiscoveryCriteria(b.reservationId(), b.bookingReference(), b.name(), b.provider(), b.type(), b.date(),
                        b.fromDate(), b.toDate(), b.contextReservationId(), 0, b.pageSize(), b.mode()));
    }

    /** Wraps text as a message for the model with the given role. */
    private static ResponseInputItem text(String role, String value) {
        return ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder().role(EasyInputMessage.Role.of(role)).content(value).build());
    }

    /** Milliseconds since the given start time in nanoseconds. */
    private static long elapsed(long started) { return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

    /** A failure that ends the turn with a short error code. */
    private static final class TurnFailure extends RuntimeException {
        final String code;

        TurnFailure(String code) {
            super(code);
            this.code = code;
        }
    }
}
