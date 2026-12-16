package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

// places and group are Google content, so only the live reply carries them.
public record AIConversationTurnResponse(UUID requestId, Status status, AIConversationResponse.Message userMessage,
        AIConversationResponse.Message assistantMessage, String errorCode, Instant createdAt, Instant completedAt,
        List<ExploreCard> places, String placesWindowId, String placesStartAt, String placesStartPlaceId, String placesTimeZone,
        List<String> options, Group group) {
    public record Group(List<GroupExplorePlace> places, ExploreWindow window) {}

    public AIConversationTurnResponse {
        places = List.copyOf(places);
        options = List.copyOf(options);
    }

    // Options aren't persisted.
    public AIConversationTurnResponse withOptions(List<String> choices) {
        return new AIConversationTurnResponse(requestId, status, userMessage, assistantMessage, errorCode, createdAt, completedAt, places,
                placesWindowId, placesStartAt, placesStartPlaceId, placesTimeZone, choices, group);
    }

    public AIConversationTurnResponse withPlaces(List<ExploreCard> cards, String windowId, String startAt, String startPlaceId,
            String timeZone) {
        return new AIConversationTurnResponse(requestId, status, userMessage, assistantMessage, errorCode, createdAt, completedAt, cards,
                windowId, startAt, startPlaceId, timeZone, options, group);
    }

    public AIConversationTurnResponse withGroup(Group shown) {
        return new AIConversationTurnResponse(requestId, status, userMessage, assistantMessage, errorCode, createdAt, completedAt, places,
                placesWindowId, placesStartAt, placesStartPlaceId, placesTimeZone, options, shown);
    }
}
