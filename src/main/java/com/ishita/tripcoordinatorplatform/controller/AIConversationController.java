package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreLookups;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.request.CreateAIConversationRequest;
import com.ishita.tripcoordinatorplatform.response.AIConversationResponse.*;
import com.ishita.tripcoordinatorplatform.service.AIConversationService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping({"/trips/{tripId}/ai/conversations","/ai/conversations"})
public class AIConversationController {
    private final CurrentUser current;
    private final AIConversationService conversations;
    private final ExploreLookups lookups;
    public AIConversationController(CurrentUser current,AIConversationService conversations,ExploreLookups lookups){
        this.current=current;this.conversations=conversations;this.lookups=lookups;}
    @PostMapping public Summary create(@PathVariable(required=false) Long tripId,
            @RequestBody(required=false) CreateAIConversationRequest request){
        if(tripId!=null && request!=null && request.initialTripId()!=null && !tripId.equals(request.initialTripId()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Initial trip does not match the route.");
        return conversations.create(tripId!=null?tripId:request==null?null:request.initialTripId(),current.require().getId(),
                request==null?null:request.initialReservationId());
    }
    @GetMapping public ConversationPage list(@PathVariable(required=false) Long tripId,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="25") int pageSize){
        return conversations.list(tripId,current.require().getId(),page,pageSize);
    }
    @GetMapping("/{conversationId}") public Detail read(@PathVariable(required=false) Long tripId,@PathVariable UUID conversationId,
            @RequestParam(defaultValue="0") long afterSequence,@RequestParam(defaultValue="50") int pageSize){
        return conversations.read(tripId,conversationId,current.require().getId(),afterSequence,pageSize);
    }
    /** Names for the places saved with one message. A place Google cannot give right now is left out; nothing is stored. */
    @GetMapping("/{conversationId}/messages/{sequence}/places") public ResponseEntity<List<PlaceName>> places(
            @PathVariable(required=false) Long tripId,@PathVariable UUID conversationId,@PathVariable long sequence){
        Long actor=current.require().getId();
        var found=new ArrayList<PlaceName>();
        for(var placeId:conversations.messagePlaceIds(tripId,conversationId,actor,sequence)){
            try{
                var place=lookups.originPlace(tripId,actor,placeId,actor);
                found.add(new PlaceName(placeId,place.name(),place.address(),place.mapsUri(),place.attributions()));
            }catch(ProviderUnavailableException|ResponseStatusException unavailable){
                // Skipped, so the chat keeps its "Suggested place" label for it.
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found);
    }
}
