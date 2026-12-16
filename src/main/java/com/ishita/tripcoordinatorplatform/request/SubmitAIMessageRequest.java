package com.ishita.tripcoordinatorplatform.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.util.UUID;

/** Reuse requestId only when retrying the exact same submission. */
public record SubmitAIMessageRequest(UUID requestId,String content,Long selectedTripId,String timeZone,boolean everyone) {
    public SubmitAIMessageRequest(UUID requestId,String content){this(requestId,content,null,null,false);}
    @JsonAnySetter public void rejectUnknownField(String name,
            Object value){throw new IllegalArgumentException("Unsupported message field: "+name);}
}
