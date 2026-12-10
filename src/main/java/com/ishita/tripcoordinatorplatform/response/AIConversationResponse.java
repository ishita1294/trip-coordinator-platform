package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.model.AIMessage;
import com.ishita.tripcoordinatorplatform.model.AIMessageChange;
import java.time.Instant;
import java.util.*;

public final class AIConversationResponse {
    private AIConversationResponse() {}
    public enum Availability { AVAILABLE, UNAVAILABLE }
    public record ReferenceState(ConversationContext.ResourceReference reference,Availability availability) {}
    public record Summary(UUID id,Long tripId,Instant createdAt,Instant updatedAt,long version,
            ConversationContext context,List<ReferenceState> references,UUID activeTurnId) {}
    public record Message(Long id, long sequence, AIMessage.Role role, String content, Instant createdAt, List<String> placeIds,
            String placesWindowId, String placesStartAt, String placesStartPlaceId, Map<String,Integer> visitMinutes,
            List<Change> changes) {}
    /** A change Ask AI suggested with a message; it only happens once the traveller confirms it. */
    public record Change(Long id, Long tripId, AIMessageChange.Kind kind, Long itemId, String placeId, Long destinationId,
            java.time.LocalDateTime startAt, java.time.LocalDateTime endAt, String timeZone, AIMessageChange.Status status) {}
    /** One place looked up from Google for this request only; nothing here is saved. */
    public record PlaceName(String placeId,String name,String address,String mapsUri,
            List<com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate.Attribution> attributions) {}
    public record Detail(Summary conversation,List<Message> messages,long afterSequence,int pageSize,
            long nextAfterSequence,boolean hasMore) {}
    public record ConversationPage(List<Summary> conversations,int page,int pageSize,long totalMatches,boolean hasMore) {}
}
