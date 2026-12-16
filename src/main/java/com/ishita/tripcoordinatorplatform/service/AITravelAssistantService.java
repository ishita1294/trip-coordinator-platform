package com.ishita.tripcoordinatorplatform.service;

import static com.ishita.tripcoordinatorplatform.service.LookupHistory.elapsed;

import com.ishita.tripcoordinatorplatform.assistant.AssistantModel;
import com.ishita.tripcoordinatorplatform.assistant.AssistantProgress;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.request.SubmitAIMessageRequest;
import com.ishita.tripcoordinatorplatform.response.AIConversationTurnResponse;
import com.openai.errors.OpenAIServiceException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

// Handles Ask AI questions; database transactions stay closed while waiting for OpenAI.
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AITravelAssistantService {
    private static final Logger log = LoggerFactory.getLogger(AITravelAssistantService.class);
    public static final int MAX_TOOL_CALLS = 6;
    private final CurrentUser current;
    private final AIConversationService conversations;
    private final AIConversationTurnService turns;
    private final AssistantReadOnlyTools tools;
    private final AssistantChanges assistantChanges;
    private final ObjectProvider<AssistantModel> model;
    private final JsonMapper json;
    private final LookupRequestReader requestReader;
    private final boolean enabled;
    private final AssistantProgress progress;
    private final DestinationRepository destinationRepository;
    private final TripRepository tripRepository;

    public AITravelAssistantService(CurrentUser current, AIConversationService conversations, AIConversationTurnService turns,
            AssistantReadOnlyTools tools, AssistantChanges assistantChanges, ObjectProvider<AssistantModel> model, JsonMapper json,
            @Value("${app.ai.assistant.enabled:false}") boolean enabled, AssistantProgress progress,
            DestinationRepository destinationRepository, TripRepository tripRepository) {
        this.progress = progress;
        this.destinationRepository = destinationRepository;
        this.tripRepository = tripRepository;
        this.current = current;
        this.conversations = conversations;
        this.turns = turns;
        this.tools = tools;
        this.assistantChanges = assistantChanges;
        this.model = model;
        this.json = json.rebuild().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
        this.requestReader = new LookupRequestReader(this.json);
        this.enabled = enabled;
    }

    public AIConversationTurnResponse submit(Long tripId, UUID conversationId, SubmitAIMessageRequest message) {
        Long actor = current.require().getId();
        UUID requestId = message.requestId();
        conversations.authorize(tripId, conversationId, actor);
        if (!enabled || model.getIfAvailable() == null)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI assistant is disabled or unavailable.");
        var claim = turns.begin(tripId, conversationId, actor, requestId, message.content());
        if (!claim.execute()) {
            log.info("Ask AI stage=turn_reuse requestId={} modelCalls=0 status={}", requestId, claim.turn().status());
            return claim.turn();
        }
        try {
            var handler = new QuestionHandler(conversations, turns, tools, assistantChanges, model, json, requestReader, progress, destinationRepository,
                    tripRepository, tripId, conversationId, actor, claim, message);
            return handler.run(message.content());
        } catch (RuntimeException failure) {
            String code = failure instanceof AnswerError f ? f.code
                    : failure instanceof ResponseStatusException r && r.getStatusCode().value() == 404
                            ? "ACCESS_CHANGED"
                            : providerLimit(failure);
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

    // Only the provider's status and error code are read, never its message, so no provider text is logged or stored.
    private static String providerLimit(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof OpenAIServiceException provider && provider.statusCode() == 429)
                return provider.code().filter("insufficient_quota"::equals).isPresent() ? "MODEL_OUT_OF_CREDIT" : "MODEL_RATE_LIMITED";
        }
        return "MODEL_OR_TURN_FAILED";
    }

    // Empty when the question is unknown, finished, expired or someone else's, so a caller cannot tell those cases apart.
    public Optional<String> stage(Long tripId, UUID conversationId, UUID requestId) {
        Long actor = current.require().getId();
        conversations.authorize(tripId, conversationId, actor);
        return progress.read(requestId, actor, conversationId);
    }

    public AIConversationTurnResponse read(Long tripId, UUID id, UUID requestId) {
        return turns.read(tripId, id, current.require().getId(), requestId);
    }
}
