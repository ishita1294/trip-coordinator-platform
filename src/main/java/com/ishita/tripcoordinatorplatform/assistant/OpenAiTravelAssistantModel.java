package com.ishita.tripcoordinatorplatform.assistant;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.responses.*;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.stereotype.Component;

/**
 * Calls OpenAI's Responses API with the assistant tools and reply schema. Automatic retries and
 * response storage are disabled.
 */
@Component
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name="app.ai.assistant.enabled",havingValue="true")
public class OpenAiTravelAssistantModel implements AssistantModel {
    /** Groups requests that share the static instructions and tool schemas. Contains no user or trip data. */
    static final String PROMPT_CACHE_KEY="ask-ai-assistant-v1";
    /** How long one call to OpenAI may take before it is given up on. The slowest normal call seen was under 10 seconds. */
    static final Duration CALL_TIMEOUT=Duration.ofSeconds(15);
    /** The start-up warm-up request may take this long, and may answer with at most this many tokens. */
    static final Duration WARMUP_TIMEOUT=Duration.ofSeconds(10);
    static final long WARMUP_MAX_OUTPUT_TOKENS=64;
    private final OpenAIClient client;
    private final String model;
    /** How much the model "thinks" before answering (for example low); blank keeps OpenAI's own default for the model. */
    private final String reasoningEffort;
    /** Which OpenAI speed tier to ask for (for example fast); blank keeps the account's normal tier. */
    private final String serviceTier;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(OpenAiTravelAssistantModel.class);
    /** The previous request's fingerprint, so each log line can say how much of the prompt front stayed the same. */
    private final java.util.concurrent.atomic.AtomicReference<AssistantPromptFingerprint> previous=new java.util.concurrent.atomic.AtomicReference<>();
    /**
     * Reads the model name, API key, optional thinking effort (OPENAI_ASSISTANT_REASONING_EFFORT) and optional speed tier
     * (OPENAI_ASSISTANT_SERVICE_TIER, for example "fast") from settings.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public OpenAiTravelAssistantModel(@Value("${app.ai.openai.assistant-model:gpt-6-sol}") String model,
            @Value("${app.ai.openai.api-key:}") String key,
            @Value("${app.ai.openai.assistant-reasoning-effort:}") String reasoningEffort,
            @Value("${app.ai.openai.assistant-service-tier:}") String serviceTier){
        var builder=OpenAIOkHttpClient.builder().fromEnv().maxRetries(0).timeout(CALL_TIMEOUT);
        if(key!=null && !key.isBlank())builder.apiKey(key);
        this.client=builder.build();this.model=model;this.reasoningEffort=blankIfNull(reasoningEffort);
        this.serviceTier=blankIfNull(serviceTier);
    }
    /** Same as above with the default effort and tier; kept for tests that set neither. */
    public OpenAiTravelAssistantModel(String model,String key){this(model,key,"","");}
    /** Same as above with a chosen effort but the normal tier; kept for the evaluation. */
    public OpenAiTravelAssistantModel(String model,String key,String reasoningEffort){this(model,key,reasoningEffort,"");}
    OpenAiTravelAssistantModel(OpenAIClient client,String model){this(client,model,"","");}
    OpenAiTravelAssistantModel(OpenAIClient client,String model,String reasoningEffort){this(client,model,reasoningEffort,"");}
    OpenAiTravelAssistantModel(OpenAIClient client,String model,String reasoningEffort,String serviceTier){
        this.client=client;this.model=model;this.reasoningEffort=blankIfNull(reasoningEffort);this.serviceTier=blankIfNull(serviceTier);
    }
    private static String blankIfNull(String value){return value==null?"":value.strip();}
    public String modelName(){return model;}
    /**
     * Sends one request to OpenAI. First it writes one log line describing the request without any trip text: the model, the
     * speed tier and cache key sent, and fingerprints showing how much of the front of the prompt matches the previous
     * request. This is what lets us see why OpenAI did or did not reuse (cache) the start of the prompt.
     */
    public Response respond(List<ResponseInputItem> input,boolean allowTools){
        var params=params(input,allowTools);
        var fingerprint=AssistantPromptFingerprint.of(params);
        try {
            log.info("Ask AI request model={} serviceTierRequested={} promptCacheKey={} reasoningEffort={} {}",model,
                    serviceTier.isBlank()?"default":serviceTier,params.promptCacheKey().orElse("none"),
                    reasoningEffort.isBlank()?"default":reasoningEffort,fingerprint.describe(previous.getAndSet(fingerprint)));
        }catch(RuntimeException ignored){/* Optional diagnostics must never change a request. */}
        return createWithOneRetry(params);
    }
    /**
     * Sends the request and, if the call hangs, drops the connection or OpenAI reports a server error (5xx), sends it once
     * more. Every other failure, including "too many requests" (429), out of quota and any other 4xx, is not repeated
     * because a second try cannot help and may cost money. With a 15 second limit per call the worst case is about 30 seconds.
     * Each retry is logged with its reason and how long the failed attempt took.
     */
    private Response createWithOneRetry(ResponseCreateParams params){
        long started=System.nanoTime();
        try {return client.responses().create(params);}
        catch(RuntimeException first){
            String reason=retryReason(first);
            if(reason==null)throw first;
            long firstMs=(System.nanoTime()-started)/1_000_000;
            log.info("Ask AI stage=model_retry reason={} attempt=2 firstAttemptMs={}",reason,firstMs);
            try {AssistantProgress.modelRetrying();}catch(RuntimeException ignored){/* Progress display must never change a request. */}
            long secondStarted=System.nanoTime();
            try {
                var response=client.responses().create(params);
                log.info("Ask AI stage=model_retry_result reason={} attempt=2 outcome=returned durationMs={}",reason,
                        (System.nanoTime()-secondStarted)/1_000_000);
                return response;
            }catch(RuntimeException second){
                log.info("Ask AI stage=model_retry_result reason={} attempt=2 outcome=failed durationMs={}",reason,
                        (System.nanoTime()-secondStarted)/1_000_000);
                throw second;
            }
        }
    }
    /** Why a failure is worth one more try: "timeout", "connection_error" or "server_error"; null means do not retry. */
    static String retryReason(Throwable failure){
        String fallback=null;
        Throwable cause=failure;
        for(int depth=0;cause!=null && depth<10;depth++,cause=cause.getCause()){
            if(cause instanceof com.openai.errors.OpenAIServiceException service)
                return service.statusCode()>=500 && service.statusCode()<=599?"server_error":null;
            if(cause instanceof java.net.SocketTimeoutException || cause instanceof java.net.http.HttpTimeoutException
                    || cause instanceof java.util.concurrent.TimeoutException)return "timeout";
            if(cause instanceof java.io.IOException || cause instanceof com.openai.errors.OpenAIIoException)fallback="connection_error";
        }
        return fallback;
    }
    /**
     * Sends one tiny request that looks like a real one (same instructions, tools and cache key) but carries a fixed
     * "Hello" and no user data, and allows only a short reply. Its only purpose is to get the network connection, the secure
     * handshake and the code paths ready before the first real question. It is not retried, has its own short time limit,
     * and does not touch the request log used to compare real requests; callers must treat any failure as unimportant.
     */
    @Override
    public void warmUp(){
        var hello=ResponseInputItem.ofEasyInputMessage(
                EasyInputMessage.builder().role(EasyInputMessage.Role.USER).content("Hello").build());
        var params=params(List.of(hello),true).toBuilder().maxOutputTokens(WARMUP_MAX_OUTPUT_TOKENS).build();
        var options=com.openai.core.RequestOptions.builder().timeout(WARMUP_TIMEOUT).build();
        client.responses().create(params,options);
    }
    /**
     * Builds the request for one model call. The thinking effort and the speed tier are only sent when configured, so
     * with no settings the request is exactly what it was before these options existed.
     */
    ResponseCreateParams params(List<ResponseInputItem> input,boolean allowTools){
        var builder=ResponseCreateParams.builder().model(model).instructions(AssistantModelContract.INSTRUCTIONS)
                .promptCacheKey(PROMPT_CACHE_KEY)
                .store(false).maxOutputTokens(4096).parallelToolCalls(false)
                .addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT)
                .inputOfResponse(input)
                .text(ResponseTextConfig.builder().format(ResponseFormatTextJsonSchemaConfig.builder()
                        .name("travel_assistant_reply_v1").strict(true)
                        .schema(JsonValue.from(AssistantModelContract.replySchema()).convert(ResponseFormatTextJsonSchemaConfig.Schema.class)).build()).build());
        if(!reasoningEffort.isBlank())builder.reasoning(com.openai.models.Reasoning.builder()
                .effort(com.openai.models.ReasoningEffort.of(reasoningEffort.toLowerCase(java.util.Locale.ROOT))).build());
        if(!serviceTier.isBlank())builder.serviceTier(ResponseCreateParams.ServiceTier.of(serviceTier.toLowerCase(java.util.Locale.ROOT)));
        if(allowTools)for(var tool:AssistantModelContract.tools())builder.addTool(tool);
        return builder.build();
    }
}
