package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

// places are Google content, so only the live reply carries them; their times are shown in placesTimeZone.
// placesWindowId is the free-time window that was searched.
public record AIConversationTurnResponse(UUID requestId, Status status, AIConversationResponse.Message userMessage,
        AIConversationResponse.Message assistantMessage, String errorCode, Instant createdAt, Instant completedAt,
        List<ExploreCard> places, String placesWindowId, String placesTimeZone) {
    public AIConversationTurnResponse {
        places = List.copyOf(places);
    }

    public AIConversationTurnResponse withPlaces(List<ExploreCard> cards, String windowId, String timeZone) {
        return new AIConversationTurnResponse(requestId, status, userMessage, assistantMessage, errorCode, createdAt, completedAt, cards,
                windowId, timeZone);
    }
}
