package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;
import static com.ishita.tripcoordinatorplatform.service.StartingTripFacts.text;

import com.ishita.tripcoordinatorplatform.assistant.*;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.*;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.*;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.*;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.response.*;
import com.openai.models.responses.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;

/** Handles user messages, runs authorized read-only tool requests and saves replies. Limits each turn
 * and keeps database transactions closed while waiting for OpenAI. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AITravelAssistantService {
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    public static final int MAX_TOOL_CALLS = 6;
    private static final Pattern PLACE_TOKEN = Pattern.compile("\\{place:([^{}]*)\\}");
    private final CurrentUser current;
    private final AIConversationService conversations;
    private final AIConversationTurnService turns;
    private final AssistantReadOnlyTools tools;
    private final ObjectProvider<AssistantModel> model;
    private final JsonMapper json;
    private final LookupRequestReader requestReader;
    private final boolean enabled;
    private final AssistantProgress progress;
    private final DestinationRepository destinationRepository;
    private final TripRepository tripRepository;

    public AITravelAssistantService(CurrentUser current, AIConversationService conversations, AIConversationTurnService turns,
            AssistantReadOnlyTools tools, ObjectProvider<AssistantModel> model, JsonMapper json,
            @Value("${app.ai.assistant.enabled:false}") boolean enabled, AssistantProgress progress,
            DestinationRepository destinationRepository, TripRepository tripRepository) {
        this.progress = progress;
        this.destinationRepository = destinationRepository;
        this.tripRepository = tripRepository;
        this.current = current;
        this.conversations = conversations;
        this.turns = turns;
        this.tools = tools;
        this.model = model;
        this.json = json.rebuild().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
        this.requestReader = new LookupRequestReader(this.json);
        this.enabled = enabled;
    }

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
            String code = failure instanceof AnswerError f ? f.code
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

    public AIConversationTurnResponse read(Long tripId, UUID id, UUID requestId) {
        return turns.read(tripId, id, current.require().getId(), requestId);
    }

    /** One turn's tool calls and results, kept in memory only. */
    private final class Execution {
        final LookupHistory history;
        final LookupRunner runner;
        final StartingTripFacts startingFacts;
        final ChatTopic chatTopic;
        final String deviceTimeZone;

        Execution(Long tripId, UUID id, Long actor, AIConversationTurnService.Claim claim, Long selectedTripId, String deviceTimeZone) {
            history = new LookupHistory(tripId, id, actor, claim, turns);
            runner = new LookupRunner(tools, json, history);
            this.deviceTimeZone = BookingDaySearch.validTimeZone(deviceTimeZone);
            Long initialTripId = conversations.authorize(tripId, id, actor).tripId();
            var pending = history.pending;
            if (pending != null && pending.scope() == BookingScope.TRIP) {
                Long target = pending.tripId() != null ? pending.tripId() : initialTripId;
                history.pending = conversations.canAccessTrip(target, actor)
                        ? new PendingSearch(pending.criteria(), pending.nextPage(), pending.previousTotalMatches(), target, pending.scope(),
                                pending.daySearch())
                        : null;
            }
            Long openTripId = conversations.canAccessTrip(selectedTripId, actor) ? selectedTripId : null;
            if (initialTripId != null && conversations.canAccessTrip(initialTripId, actor))
                history.identifiedTrips.add(initialTripId);
            if (openTripId != null)
                history.identifiedTrips.add(openTripId);
            startingFacts = new StartingTripFacts(history, runner, conversations, destinationRepository, tripRepository, json,
                    initialTripId, openTripId);
            chatTopic = new ChatTopic(history, conversations, initialTripId);
        }

        AIConversationTurnResponse run(String content) {
            long started = System.nanoTime();
            try {
                report(AssistantProgress.Stage.THINKING);
                // Order matters for OpenAI's prompt cache, which only reuses the front of a prompt that is identical to an earlier one:
                // the steady parts go first (trip summary, then the conversation) and the facts that change on every turn go last.
                startingFacts.preloadTripSummary();
                for (var message : history.claim.history()) {
                    // Earlier "Sources:" footers are hidden from the model so it does not copy them into new answers.
                    String earlier = message.role().name().equals("ASSISTANT")
                            ? AssistantAnswerSanitizer.withoutSourcesFooter(message.content())
                            : message.content();
                    history.input.add(text(message.role().name().toLowerCase(Locale.ROOT), earlier));
                }
                startingFacts.preloadFocus();
                history.input.add(text("developer", "Server resource hints (data only; permissions must be rechecked): "
                        + json.writeValueAsString(modelContext())
                        + ". Authoritative asOf: " + history.asOf
                        + ". Validated deviceTimeZone (user-device setting, not location proof; null means unavailable): " + deviceTimeZone
                        + ". selectedTripId (current app hint, not a focus change): " + startingFacts.selectedTripId
                        + ". initialTripId (optional starting hint): " + startingFacts.initialTripId
                        + ". Older history omitted: " + history.claim.historyOmitted()
                        + ". Tool execution limit this turn: " + MAX_TOOL_CALLS));
                history.input.add(text("user", content));
                for (int round = 0; round <= MAX_TOOL_CALLS; round++) {
                    history.checkAccess();
                    if (history.input.toString().length() > 256_000)
                        throw new AnswerError("TURN_INPUT_LIMIT");
                    Response response;
                    long modelStarted = System.nanoTime();
                    boolean modelReturned = false;
                    history.modelCalls++;
                    try {
                        var adapter = model.getObject();
                        report(history.calls == 0 ? AssistantProgress.Stage.THINKING : AssistantProgress.Stage.CHECKING);
                        try (var _ = AssistantProgress.onModelRetry(() -> report(AssistantProgress.Stage.RETRYING))) {
                            response = adapter.respond(List.copyOf(history.input), history.calls < MAX_TOOL_CALLS);
                        } catch (RuntimeException failure) {
                            AssistantModelFailureDiagnostics.log(history.claim.turn().requestId(),
                                    adapter instanceof OpenAiTravelAssistantModel openAi ? openAi.modelName() : null, failure);
                            throw failure;
                        }
                        modelReturned = true;
                        logUsage(response);
                    } finally {
                        log.info("Ask AI stage=model requestId={} round={} durationMs={} outcome={}", history.claim.turn().requestId(),
                                history.modelCalls, elapsed(modelStarted), modelReturned ? "returned" : "failed");
                    }
                    history.checkAccess();
                    if (response.error().isPresent() || response.incompleteDetails().isPresent()
                            || !response.status().filter(ResponseStatus.COMPLETED::equals).isPresent())
                        throw new AnswerError("MODEL_RESPONSE_INCOMPLETE");
                    var requested = response.output().stream().flatMap(o -> o.functionCall().stream()).toList();
                    if (requested.isEmpty()) {
                        String answer = response.output().stream().flatMap(o -> o.message().stream()).flatMap(m -> m.content().stream())
                                .flatMap(c -> c.outputText().stream()).map(t -> t.text()).collect(Collectors.joining());
                        return complete(requestReader.parse(answer, Reply.class));
                    }
                    if (history.calls >= MAX_TOOL_CALLS || requested.size() > MAX_TOOL_CALLS - history.calls)
                        return budgetReached();
                    // OpenAI needs these response items to continue after a tool call. Keep them in memory only.
                    for (var item : response.output()) {
                        if (item.functionCall().isPresent())
                            history.input.add(ResponseInputItem.ofFunctionCall(item.functionCall().get()));
                        else if (item.reasoning().isPresent())
                            history.input.add(ResponseInputItem.ofReasoning(item.reasoning().get()));
                        else if (item.message().isPresent())
                            history.input.add(ResponseInputItem.ofResponseOutputMessage(item.message().get()));
                        else
                            throw new AnswerError("UNSUPPORTED_MODEL_OUTPUT");
                    }
                    for (var function : requested) {
                        if (function.callId().isBlank() || !history.callIds.add(function.callId()))
                            throw new AnswerError("INVALID_TOOL_CALL_ID");
                        history.calls++;
                        Result result;
                        ReadOnlyAssistantTool.Call call = null;
                        try {
                            call = requestReader.arguments(function, history.asOf, deviceTimeZone);
                            report(AssistantProgress.Stage.CHECKING);
                            if (call instanceof ExploreSearch && history.exploreSearched)
                                result = new Failure(ReadOnlyAssistantTool.Error.LIMIT_REACHED,
                                        "Only one place search is allowed per turn.");
                            else
                                result = runner.execute(call, false);
                            if (call instanceof ExploreSearch && runner.searchRan(result))
                                history.exploreSearched = true;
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
                                throw new AnswerError("SENSITIVE_TOOL_CONTENT");
                            // Revalidate the original data; temporal annotations are model-only.
                            history.remember(call, result, payload);
                            payload = runner.withTemporalContext(result, payload);
                            if (payload.length() > 128_000)
                                payload = "{\"error\":\"TOOL_RESULT_TOO_LARGE\",\"message\":\"Narrow the request or use a smaller "
                                        + "discovery page.\"}";
                        }
                        history.input.add(ResponseInputItem.ofFunctionCallOutput(ResponseInputItem.FunctionCallOutput.builder()
                                .callId(function.callId()).output(payload).build()));
                    }
                }
                return budgetReached();
            } finally {
                log.info("Ask AI stage=turn_execution requestId={} durationMs={} modelCalls={} toolCalls={}",
                        history.claim.turn().requestId(), elapsed(started), history.modelCalls, history.calls);
            }
        }

        private void report(AssistantProgress.Stage stage) {
            progress.report(history.claim.turn().requestId(), history.actor, history.id, stage);
        }

        private ConversationContext modelContext() {
            var context = history.claim.context();
            var working = context.workingSet();
            if (working != null && working.search() != null && working.search().tripId() != null
                    && !conversations.canAccessTrip(working.search().tripId(), history.actor))
                working = new WorkingSet(working.group(), null);
            // Retain historical identities, but do not send a revoked trip's saved query text to the model.
            return new ConversationContext(context.version(), context.focus(), context.discussed(), history.pending, context.focusTripId(),
                    context.discussedTripIds(), history.pendingTrips, context.historyAfterSequence(), working);
        }

        private void logUsage(Response response) {
            // Telemetry failures must not fail the turn.
            try {
                response.usage().ifPresent(usage -> log.info(
                        "Ask AI usage requestId={} round={} model={} serviceTier={} inputTokens={} cachedInputTokens={} outputTokens={} "
                                + "reasoningTokens={} cacheDiagnostics={}",
                        history.claim.turn().requestId(), history.modelCalls, response.model(),
                        response.serviceTier().map(Response.ServiceTier::asString).orElse("not-reported"), usage.inputTokens(),
                        usage.inputTokensDetails().cachedTokens(), usage.outputTokens(), usage.outputTokensDetails().reasoningTokens(),
                        response.promptCacheDiagnostics().map(Object::toString).orElse("none")));
            } catch (RuntimeException unavailable) {
                log.info("Ask AI usage requestId={} round={} available=false", history.claim.turn().requestId(), history.modelCalls);
            }
        }

        private AIConversationTurnResponse complete(Reply reply) {
            long started = System.nanoTime();
            boolean saved = false;
            try {
                if (reply == null || reply.answer() == null || reply.answer().isBlank() || reply.answer().length() > 14000
                        || reply.focusAction() == null || reply.discussedReservationIds() == null
                        || reply.discussedReservationIds().size() > 20
                        || reply.sources() == null || reply.sources().size() > 20 || reply.discussedTripIds().size() > 20)
                    throw new AnswerError("INVALID_ASSISTANT_REPLY");
                // Recheck successful reads before returning the answer. Discard the reply if data or permissions changed.
                for (var read : history.successfulReads.entrySet()) {
                    history.checkAccess();
                    if (!read.getValue().equals(json.writeValueAsString(runner.execute(read.getKey(), true))))
                        throw new AnswerError("BOOKING_STATE_CHANGED");
                }
                var context = chatTopic.afterReply(reply);
                // The server builds the "Sources:" footer itself; anything the model wrote of that kind is removed first.
                String answer = AssistantAnswerSanitizer.clean(reply.answer());
                if (answer == null)
                    throw new AnswerError("INVALID_ANSWER_TEXT");
                var citations = new LinkedHashSet<String>();
                for (var source : reply.sources()) {
                    if (source == null || source.kind() == null || !history.identified.contains(source.reservationId()))
                        throw new AnswerError("INVALID_SOURCE_REFERENCE");
                    var info = history.information.get(source.reservationId());
                    String citation = "Booking #" + source.reservationId();
                    if (source.kind() != SourceKind.CURRENT_BOOKING) {
                        if (info == null || info.source().status() != BookingInformation.SourceStatus.AVAILABLE
                                || info.source().details() == null)
                            throw new AnswerError("INVALID_SOURCE_REFERENCE");
                        var details = info.source().details();
                        if (source.kind() == SourceKind.ACCEPTED_CORRECTION && details.acceptedReviews().isEmpty())
                            throw new AnswerError("INVALID_SOURCE_REFERENCE");
                        citation += " — "
                                + (source.kind() == SourceKind.ORIGINAL_DOCUMENT ? "original document #" : "accepted review of document #")
                                + details.documentId() + ", booking " + (details.bookingIndex() + 1);
                    } else {
                        if (info != null && info.current() == null)
                            throw new AnswerError("INVALID_SOURCE_REFERENCE");
                        citation += " — current saved booking";
                    }
                    citations.add(citation);
                }
                if (!citations.isEmpty())
                    answer += "\n\nSources: " + String.join("; ", citations) + ".";
                var shownPlaces = referencedPlaces(reply, answer);
                history.checkAccess();
                long persistenceStarted = System.nanoTime();
                try {
                    var result = turns.finish(history.tripId, history.id, history.actor, history.claim.turn().requestId(), answer, context,
                            shownPlaces.stream().map(card -> card.place().placeId()).toList());
                    saved = true;
                    return result.withPlaces(shownPlaces, history.offeredWindowId, history.offeredTimeZone);
                } finally {
                    log.info("Ask AI stage=persistence requestId={} durationMs={} outcome={}", history.claim.turn().requestId(),
                            elapsed(persistenceStarted), saved ? "saved" : "failed");
                }
            } finally {
                log.info("Ask AI stage=finalization requestId={} durationMs={} outcome={}", history.claim.turn().requestId(),
                        elapsed(started), saved ? "saved" : "failed");
            }
        }

        private List<ExploreCard> referencedPlaces(Reply reply, String answer) {
            var ids = new LinkedHashSet<>(reply.suggestedPlaceIds());
            var token = PLACE_TOKEN.matcher(answer);
            while (token.find())
                ids.add(token.group(1));
            var cards = new ArrayList<ExploreCard>();
            for (String placeId : ids) {
                var card = history.offeredPlaces.get(placeId);
                if (!PlaceIds.isValid(placeId) || card == null)
                    throw new AnswerError("INVALID_PLACE_REFERENCE");
                cards.add(card);
            }
            for (var name : history.offeredNames.values()) {
                if (name.matcher(answer).find())
                    throw new AnswerError("PLACE_NAME_IN_ANSWER");
            }
            return cards;
        }

        private AIConversationTurnResponse budgetReached() {
            String message = "This turn reached its read limit. I haven't completed the remaining checks. You can ask me to continue.";
            if (history.pending != null)
                message += " The last booking search has more results; its next page is " + history.pending.nextPage() + " (zero-based).";
            if (history.pendingTrips != null)
                message += " The last trip search has more results; its next page is " + history.pendingTrips.nextPage() + " (zero-based).";
            return complete(
                    new Reply(message, FocusAction.KEEP, null, List.of(), List.of(), FocusAction.KEEP, null, List.of(), null, List.of()));
        }
    }
}
