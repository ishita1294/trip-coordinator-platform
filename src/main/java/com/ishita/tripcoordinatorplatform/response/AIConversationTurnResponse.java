package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreCard;
import com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** places holds this turn's live place cards for the screen only; they are never saved and are empty when a turn is read later. */
public record AIConversationTurnResponse(UUID requestId,Status status,AIConversationResponse.Message userMessage,
        AIConversationResponse.Message assistantMessage,String errorCode,Instant createdAt,Instant completedAt,List<ExploreCard> places) {
    public AIConversationTurnResponse {
        places=places==null?List.of():List.copyOf(places);
    }
    public AIConversationTurnResponse withPlaces(List<ExploreCard> cards){
        return new AIConversationTurnResponse(requestId,status,userMessage,assistantMessage,errorCode,createdAt,completedAt,cards);
    }
}
