package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.request.CreateAIConversationRequest;
import com.ishita.tripcoordinatorplatform.response.AIConversationResponse.*;
import com.ishita.tripcoordinatorplatform.service.AIConversationService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

/**
 * Allows signed-in users to create conversations and view their own messages. The server handles
 * AI responses and tool execution.
 */
@RestController
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping({"/trips/{tripId}/ai/conversations","/ai/conversations"})
public class AIConversationController {
    private final CurrentUser current;
    private final AIConversationService conversations;
    public AIConversationController(CurrentUser current,AIConversationService conversations){this.current=current;this.conversations=conversations;}
    @PostMapping public Summary create(@PathVariable(required=false) Long tripId,@RequestBody(required=false) CreateAIConversationRequest request){
        if(tripId!=null && request!=null && request.initialTripId()!=null && !tripId.equals(request.initialTripId()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Initial trip does not match the route.");
        return conversations.create(tripId!=null?tripId:request==null?null:request.initialTripId(),current.require().getId(),request==null?null:request.initialReservationId());
    }
    @GetMapping public ConversationPage list(@PathVariable(required=false) Long tripId,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="25") int pageSize){
        return conversations.list(tripId,current.require().getId(),page,pageSize);
    }
    @GetMapping("/{conversationId}") public Detail read(@PathVariable(required=false) Long tripId,@PathVariable UUID conversationId,
            @RequestParam(defaultValue="0") long afterSequence,@RequestParam(defaultValue="50") int pageSize){
        return conversations.read(tripId,conversationId,current.require().getId(),afterSequence,pageSize);
    }
}
