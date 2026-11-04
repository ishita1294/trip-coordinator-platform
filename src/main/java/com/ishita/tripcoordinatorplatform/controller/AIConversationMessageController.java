package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.request.SubmitAIMessageRequest;
import com.ishita.tripcoordinatorplatform.response.AIConversationTurnResponse;
import com.ishita.tripcoordinatorplatform.response.AssistantStageResponse;
import com.ishita.tripcoordinatorplatform.service.AITravelAssistantService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/**
 * Accepts user messages and returns their saved turn results. Only the server can create assistant
 * replies or execute tools.
 */
@RestController
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping({"/trips/{tripId}/ai/conversations/{conversationId}","/ai/conversations/{conversationId}"})
public class AIConversationMessageController {
    private final AITravelAssistantService assistant;
    public AIConversationMessageController(AITravelAssistantService assistant){this.assistant=assistant;}
    @PostMapping("/messages") public ResponseEntity<AIConversationTurnResponse> submit(@PathVariable(required=false) Long tripId,@PathVariable UUID conversationId,
            @RequestBody SubmitAIMessageRequest request,jakarta.servlet.http.HttpServletRequest servletRequest){
        servletRequest.setAttribute(com.ishita.tripcoordinatorplatform.assistant.AssistantRequestTimingFilter.REQUEST_ID_ATTRIBUTE,request.requestId());
        var response=assistant.submit(tripId,conversationId,request.requestId(),request.content(),request.selectedTripId(),request.timeZone());
        return ResponseEntity.status(response.status()==com.ishita.tripcoordinatorplatform.model.AIConversationTurn.Status.RUNNING?HttpStatus.ACCEPTED:HttpStatus.OK).body(response);
    }
    @GetMapping("/turns/{requestId}") public AIConversationTurnResponse read(@PathVariable(required=false) Long tripId,@PathVariable UUID conversationId,@PathVariable UUID requestId){
        return assistant.read(tripId,conversationId,requestId);
    }
    /**
     * Tells the person who asked a question which step Ask AI is on right now, so the screen can show real progress while
     * they wait. It answers 404 for an unknown, finished or expired question and for anyone but the asker.
     */
    @GetMapping("/turns/{requestId}/stage") public AssistantStageResponse stage(@PathVariable(required=false) Long tripId,
            @PathVariable UUID conversationId,@PathVariable UUID requestId){
        return assistant.stage(tripId,conversationId,requestId).map(AssistantStageResponse::new)
                .orElseThrow(()->new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
