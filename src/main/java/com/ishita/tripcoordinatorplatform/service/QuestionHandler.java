package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.AITravelAssistantService.MAX_TOOL_CALLS;
import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;
import static com.ishita.tripcoordinatorplatform.service.StartingTripFacts.text;

import com.ishita.tripcoordinatorplatform.assistant.AssistantAnswerSanitizer;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModel;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelContract.Reply;
import com.ishita.tripcoordinatorplatform.assistant.AssistantModelFailureDiagnostics;
import com.ishita.tripcoordinatorplatform.assistant.AssistantProgress;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.PendingSearch;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.WorkingSet;
import com.ishita.tripcoordinatorplatform.assistant.OpenAiTravelAssistantModel;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreGroup;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Failure;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Result;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.request.SubmitAIMessageRequest;
import com.ishita.tripcoordinatorplatform.response.AIConversationTurnResponse;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseStatus;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;

// One question's model rounds and tool calls, kept in memory only.
final class QuestionHandler {
    // Same logger as the service so every Ask AI log line keeps one source.
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    private final AIConversationService conversations;
    private final ObjectProvider<AssistantModel> model;
    private final JsonMapper json;
    private final LookupRequestReader requestReader;
    private final AssistantProgress progress;
    private final LookupHistory history;
    private final LookupRunner runner;
    private final StartingTripFacts startingFacts;
    private final AnswerChecker answerChecker;
    private final String deviceTimeZone;
    private final boolean everyone;
    private final boolean justMeOnGroupTrip;

    QuestionHandler(AIConversationService conversations, AIConversationTurnService turns, AssistantReadOnlyTools tools,
            AssistantChanges assistantChanges, ObjectProvider<AssistantModel> model, JsonMapper json, LookupRequestReader requestReader, AssistantProgress progress,
            DestinationRepository destinationRepository, TripRepository tripRepository, Long tripId, UUID id, Long actor,
            AIConversationTurnService.Claim claim, SubmitAIMessageRequest message) {
        this.conversations = conversations;
        this.model = model;
        this.json = json;
        this.requestReader = requestReader;
        this.progress = progress;
        history = new LookupHistory(tripId, id, actor, claim, turns);
        runner = new LookupRunner(tools, json, history);
        this.deviceTimeZone = BookingDaySearch.validTimeZone(message.timeZone());
        Long initialTripId = conversations.authorize(tripId, id, actor).tripId();
        // The switch only counts on a group trip, whatever the client sent.
        boolean groupTrip = initialTripId != null
                && tripRepository.findById(initialTripId).filter(trip -> trip.getTripType() == TripType.GROUP).isPresent();
        everyone = message.everyone() && groupTrip;
        justMeOnGroupTrip = groupTrip && !everyone;
        history.conversationTripId = initialTripId;
        var pending = history.pending;
        if (pending != null && pending.scope() == BookingScope.TRIP) {
            Long target = pending.tripId() != null ? pending.tripId() : initialTripId;
            history.pending = conversations.canAccessTrip(target, actor)
                    ? new PendingSearch(pending.criteria(), pending.nextPage(), pending.previousTotalMatches(), target, pending.scope(),
                            pending.daySearch())
                    : null;
        }
        Long openTripId = conversations.canAccessTrip(message.selectedTripId(), actor) ? message.selectedTripId() : null;
        if (initialTripId != null && conversations.canAccessTrip(initialTripId, actor))
            history.identifiedTrips.add(initialTripId);
        if (openTripId != null)
            history.identifiedTrips.add(openTripId);
        startingFacts = new StartingTripFacts(history, runner, conversations, destinationRepository, tripRepository, json,
                initialTripId, openTripId);
        var chatTopic = new ChatTopic(history, conversations, initialTripId);
        answerChecker = new AnswerChecker(history, runner, chatTopic, turns, json, assistantChanges);
    }

    AIConversationTurnResponse run(String content) {
        long started = System.nanoTime();
        try {
            report(AssistantProgress.Stage.THINKING);
            // Steady parts go first and per-turn facts last, so OpenAI's prompt cache can reuse the front of the prompt.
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
                    + (everyone ? ". Audience (the traveller's Just me / Everyone switch): everyone" : "")
                    + (justMeOnGroupTrip ? ". The traveller has Just me selected on a group trip: if the question is clearly about the whole group, answer for the traveller and suggest switching to Everyone." : "")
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
                    report(history.calls == 0 ? AssistantProgress.Stage.THINKING : history.afterLookup);
                    try (var _ = AssistantProgress.onModelRetry(() -> report(AssistantProgress.Stage.RETRYING))) {
                        response = adapter.respond(List.copyOf(history.input), history.calls < MAX_TOOL_CALLS, everyone);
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
                        history.afterLookup = switch (call) {
                            case ExploreSearch search -> search.windowId() == null ? AssistantProgress.Stage.CHECKING_FREE_TIME
                                    : AssistantProgress.Stage.FINDING_PLACES;
                            case ExploreGroup group -> group.windowId() == null ? AssistantProgress.Stage.CHECKING_FREE_TIME
                                    : AssistantProgress.Stage.FINDING_PLACES;
                            default -> AssistantProgress.Stage.CHECKING;
                        };
                        report(history.afterLookup);
                        boolean placeSearch = call instanceof ExploreSearch || call instanceof ExploreGroup;
                        if (call instanceof ExploreGroup && !everyone)
                            result = new Failure(ReadOnlyAssistantTool.Error.INVALID_ARGUMENT,
                                    "The audience is just me. Use explorePlaces, or suggest the traveller switches to Everyone.");
                        else if (call instanceof ExploreSearch && everyone)
                            result = new Failure(ReadOnlyAssistantTool.Error.INVALID_ARGUMENT,
                                    "The audience is everyone. Use explorePlacesForEveryone.");
                        else if (placeSearch && history.exploreSearched)
                            result = new Failure(ReadOnlyAssistantTool.Error.LIMIT_REACHED,
                                    "Only one place search is allowed per turn.");
                        else
                            result = runner.execute(call, false);
                        if (placeSearch && runner.searchRan(result))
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
        // A failure to log usage is not worth failing the turn.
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
    }}
