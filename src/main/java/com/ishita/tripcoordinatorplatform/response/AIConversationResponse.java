package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.model.AIMessage;
import java.time.Instant;
import java.util.*;

public final class AIConversationResponse {
    private AIConversationResponse() {}
    public enum Availability { AVAILABLE, UNAVAILABLE }
    public record ReferenceState(ConversationContext.ResourceReference reference,Availability availability) {}
    public record Summary(UUID id,Long tripId,Instant createdAt,Instant updatedAt,long version,
            ConversationContext context,List<ReferenceState> references,UUID activeTurnId) {}
    /** placeIds are the Google place IDs the answer referred to, in order; the names are never saved. */
    public record Message(Long id,long sequence,AIMessage.Role role,String content,Instant createdAt,List<String> placeIds) {}
    public record Detail(Summary conversation,List<Message> messages,long afterSequence,int pageSize,
            long nextAfterSequence,boolean hasMore) {}
    public record ConversationPage(List<Summary> conversations,int page,int pageSize,long totalMatches,boolean hasMore) {}
}
