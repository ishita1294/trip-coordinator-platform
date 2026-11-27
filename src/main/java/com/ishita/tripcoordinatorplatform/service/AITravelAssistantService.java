package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;
import static com.ishita.tripcoordinatorplatform.service.StartingTripFacts.text;

import com.ishita.tripcoordinatorplatform.assistant.*;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.*;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.*;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.*;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.response.*;
import com.openai.models.responses.*;
import java.time.*;
import java.util.*;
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
        final AnswerChecker answerChecker;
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
            var chatTopic = new ChatTopic(history, conversations, initialTripId);
            answerChecker = new AnswerChecker(history, runner, chatTopic, turns, json);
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
                        return answerChecker.complete(requestReader.parse(answer, Reply.class));
                    }
                    if (history.calls >= MAX_TOOL_CALLS || requested.size() > MAX_TOOL_CALLS - history.calls)
                        return answerChecker.budgetReached();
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
                return answerChecker.budgetReached();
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
    }
}
