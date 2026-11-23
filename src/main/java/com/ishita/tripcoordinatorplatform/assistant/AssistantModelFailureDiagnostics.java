package com.ishita.tripcoordinatorplatform.assistant;

import com.openai.errors.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;

/** Logs allowlisted failure metadata. Provider bodies and exception messages are never inspected. */
public final class AssistantModelFailureDiagnostics {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AssistantModelFailureDiagnostics.class);
    private AssistantModelFailureDiagnostics(){}

    public static void log(UUID requestId,String model,RuntimeException failure){
        // Diagnostics must not prevent the original failure from being persisted.
        try {
            String category="UNKNOWN",providerRequestId=null;
            Integer status=null;
            Throwable cause=failure;
            for(int depth=0;cause!=null && depth<10;depth++,cause=cause.getCause()){
                if(cause instanceof OpenAIServiceException service){
                    status=service.statusCode();
                    category=status==401 || status==403?"AUTHENTICATION":status==429?"RATE_LIMIT":
                            status>=500 && status<=599?"PROVIDER_5XX":status>=400 && status<=499?"PROVIDER_REJECTION":"UNKNOWN";
                    providerRequestId=service.headers().values("x-request-id").stream().findFirst().orElse(null);
                    break;
                }
                if(cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                        || cause instanceof java.util.concurrent.TimeoutException){category="TIMEOUT";break;}
                if(cause instanceof OpenAIInvalidDataException){category="RESPONSE_HANDLING";break;}
                if(cause instanceof IOException || cause instanceof OpenAIIoException)category="TRANSPORT";
            }
            log.warn("Ask AI stage=model_failure requestId={} model={} exceptionClass={} category={} upstreamStatus={} " +
                    "providerRequestId={}",
                    requestId,safe(model),failure.getClass().getName(),category,status,safe(providerRequestId));
        }catch(RuntimeException diagnosticFailure){
            log.warn("Ask AI stage=model_failure requestId={} category=UNKNOWN diagnosticMetadataUnavailable=true",requestId);
        }
    }
    private static String safe(String value){
        return value!=null && value.matches("[A-Za-z0-9_.:-]{1,128}")?value:"unavailable";
    }
}
