package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status;
import java.time.Instant;
import java.util.UUID;

/**
 * Returns a submission's saved status and messages. Trying again after failure or interruption
 * requires a new request ID.
 */
public record AIConversationTurnResponse(UUID requestId,Status status,AIConversationResponse.Message userMessage,
        AIConversationResponse.Message assistantMessage,String errorCode,Instant createdAt,Instant completedAt) {}
