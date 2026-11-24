package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.*;
import com.ishita.tripcoordinatorplatform.response.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Records submissions and their results so retries do not run the same turn again. Uses short
 * database transactions; model and tool calls happen elsewhere.
 */
@Service
public class AIConversationTurnService {
    public record Claim(boolean execute,AIConversationTurnResponse turn,ConversationContext context,
            List<AIConversationResponse.Message> history,boolean historyOmitted) {}
    private final AIConversationService conversations;
    private final AIConversationTurnRepository turns;
    private final AIMessageRepository messages;
    private final Clock clock;
    public AIConversationTurnService(AIConversationService conversations,AIConversationTurnRepository turns,AIMessageRepository messages){
        this(conversations,turns,messages,Clock.systemUTC());
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AIConversationTurnService(AIConversationService conversations,AIConversationTurnRepository turns,AIMessageRepository messages,
            org.springframework.beans.factory.ObjectProvider<Clock> clocks){
        this(conversations,turns,messages,clocks.getIfAvailable(Clock::systemUTC));
    }
    AIConversationTurnService(AIConversationService conversations,AIConversationTurnRepository turns,AIMessageRepository messages,
            Clock clock){
        this.conversations=conversations;this.turns=turns;this.messages=messages;
        this.clock=clock;
    }
    @Transactional
    public Claim begin(Long tripId,UUID id,Long actor,UUID requestId,String content){
        var c=conversations.owned(tripId,id,actor,true);
        if(requestId==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A request ID is required.");
        AIConversationService.validateMessage(content);
        var existing=turns.findByConversation_IdAndRequestId(id,requestId).orElse(null);
        if(existing!=null){
            if(!existing.getContentSha256().equals(hash(content)))throw conflict("Request ID belongs to a different message.");
            expire(c,existing);
            return new Claim(false,response(id,existing),c.getContext(),List.of(),false);
        }
        if(c.getActiveTurnId()!=null){
            var active=turns.findByConversation_IdAndRequestId(id,
                    c.getActiveTurnId()).orElseThrow(()->conflict("Conversation turn state is inconsistent."));
            expire(c,active);
            if(c.getActiveTurnId()!=null)throw conflict("Another turn is running; retrieve its state before submitting again.");
        }
        // History helps interpret follow-up questions, but current booking facts must come from fresh tool reads.
        var recent=messages.findByConversation_IdOrderBySequenceDesc(id,PageRequest.of(0,21));
        var history=new ArrayList<AIConversationResponse.Message>();int length=0;
        for(var m:recent){if(m.getSequence()<=c.getContext().historyAfterSequence())continue;
        if(history.size()==20 || length+m.getContent().length()>48_000)break;
            history.addFirst(new AIConversationResponse.Message(m.getId(),m.getSequence(),m.getRole(),m.getContent(),m.getCreatedAt(),List.of()));
            length+=m.getContent().length();}
        boolean omitted=recent.size()>history.size();
        // Do not pass old trip facts back to the model after access to a referenced trip is revoked.
        boolean accessChanged=c.getInitialTripId()!=null && !conversations.canAccessTrip(c.getInitialTripId(),actor)
                || c.getContext().workingSet()!=null && c.getContext().workingSet().search()!=null
                    && c.getContext().workingSet().search().tripId()!=null
                            && !conversations.canAccessTrip(c.getContext().workingSet().search().tripId(),actor)
                || c.getContext().focusTripId()!=null && !conversations.canAccessTrip(c.getContext().focusTripId(),actor)
                || c.getContext().discussedTripIds().stream().anyMatch(t->!conversations.canAccessTrip(t,actor))
                || conversations.authorize(tripId,id,
                        actor).references().stream().anyMatch(r->r.availability()==AIConversationResponse.Availability.UNAVAILABLE)
                || c.getContext().pendingSearch()!=null
                        && c.getContext().pendingSearch()
                        .scope()==com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope.TRIP
                        && !conversations.canAccessTrip(
                        c.getContext().pendingSearch().tripId()!=null?c.getContext().pendingSearch().tripId():c.getInitialTripId(),actor);
        if(accessChanged){history.clear();omitted=true;}
        var user=conversations.appendOwned(c,AIMessage.Role.USER,content);
        // Keep old answers excluded even after inaccessible references are removed in a later turn.
        if(accessChanged)c.changeContext(c.getContext().withHistoryAfter(user.sequence()-1));
        var turn=new AIConversationTurn(c,requestId,hash(content),user.sequence(),clock.instant());
        turns.saveAndFlush(turn);c.setActiveTurnId(requestId);
        return new Claim(true,response(id,turn),c.getContext(),List.copyOf(history),omitted);
    }
    @Transactional
    public AIConversationTurnResponse finish(Long tripId,UUID id,Long actor,UUID requestId,String answer,ConversationContext context,
            List<String> placeIds){
        var c=conversations.owned(tripId,id,actor,true);var turn=turns.findByConversation_IdAndRequestId(id,requestId).orElseThrow();
        requireRunning(c,turn);
        if(context.historyAfterSequence()<c.getContext()
                .historyAfterSequence())throw conflict("Conversation history changed; no answer was saved.");
        conversations.validateContext(c.getInitialTripId(),actor,context,c.getContext());
        var assistant=conversations.appendOwned(c,AIMessage.Role.ASSISTANT,answer,placeIds);
        c.changeContext(context);c.setActiveTurnId(null);turn.complete(assistant.sequence());turns.saveAndFlush(turn);
        return response(id,turn);
    }
    @Transactional
    public void fail(Long tripId,UUID id,Long actor,UUID requestId,String code){
        // Check ownership even if trip membership was removed during generation. This cleanup returns no messages.
        var c=conversations.ownedForTurnCleanup(tripId,id,actor);
        var turn=turns.findByConversation_IdAndRequestId(id,requestId).orElseThrow();
        if(turn.getStatus()==AIConversationTurn.Status.RUNNING && requestId.equals(c.getActiveTurnId())){
            turn.fail(code,false);c.setActiveTurnId(null);turns.saveAndFlush(turn);
        }
    }
    @Transactional
    public AIConversationTurnResponse read(Long tripId,UUID id,Long actor,UUID requestId){
        var c=conversations.owned(tripId,id,actor,true);
        var turn=turns.findByConversation_IdAndRequestId(id,
                requestId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Turn is unavailable."));
        expire(c,turn);return response(id,turn);
    }
    @Transactional(readOnly=true)
    public void requireActive(Long tripId,UUID id,Long actor,UUID requestId){
        var c=conversations.owned(tripId,id,actor,false);
        requireRunning(c,turns.findByConversation_IdAndRequestId(id,requestId).orElseThrow());
    }
    private void expire(AIConversation c,AIConversationTurn turn){
        if(turn.getStatus()==AIConversationTurn.Status.RUNNING && !turn.getExpiresAt().isAfter(clock.instant())){
            turn.fail("TURN_INTERRUPTED",true);if(turn.getRequestId().equals(c.getActiveTurnId()))c.setActiveTurnId(null);
            turns.saveAndFlush(turn);
        }
    }
    private void requireRunning(AIConversation c,AIConversationTurn turn){
        if(!turn.getRequestId().equals(c.getActiveTurnId()) || turn.getStatus()!=AIConversationTurn.Status.RUNNING
                || !turn.getExpiresAt().isAfter(clock.instant()))
            throw conflict("Turn has expired or was replaced; no answer was saved.");
    }
    private AIConversationTurnResponse response(UUID id,AIConversationTurn turn){
        return new AIConversationTurnResponse(turn.getRequestId(),turn.getStatus(),message(id,turn.getUserSequence()),
                turn.getAssistantSequence()==null?null:message(id,
                        turn.getAssistantSequence()),turn.getErrorCode(),turn.getCreatedAt(),turn.getCompletedAt(),null);
    }
    private AIConversationResponse.Message message(UUID id,long sequence){
        var m=messages.findByConversation_IdAndSequence(id,sequence).orElseThrow();
        var placeIds=conversations.placeIds(List.of(m.getId())).getOrDefault(m.getId(),List.of());
        return new AIConversationResponse.Message(m.getId(),m.getSequence(),m.getRole(),m.getContent(),m.getCreatedAt(),placeIds);
    }
    private static String hash(String value){
            try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static ResponseStatusException conflict(String text){return new ResponseStatusException(HttpStatus.CONFLICT,text);}
}
