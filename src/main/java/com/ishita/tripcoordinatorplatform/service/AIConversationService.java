package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantExplore;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext;
import com.ishita.tripcoordinatorplatform.assistant.ConversationContext.ResourceReference;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope;
import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.time.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import java.util.regex.Pattern;
import static com.ishita.tripcoordinatorplatform.response.AIConversationResponse.*;

/**
 * Creates and retrieves conversations for their owner, with optional authorized trip context. The calling code
 * must use the authenticated user ID.
 */
@Service
public class AIConversationService {
    static final int MAX_SAVED_PLACES = AssistantExplore.MAX_PLACES + ReadOnlyAssistantTool.MAX_ITINERARY_ITEMS;
    public static final int MAX_MESSAGE_LENGTH=16_000;
    private static final Pattern CREDENTIAL=Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+|\\b(?:AKIA|ASIA)[A-Z0-9]{16}\\b"
                    + "|\\bsk-(?:proj-)?[A-Za-z0-9_-]{16,}|-----BEGIN [A-Z ]*PRIVATE KEY-----|(?i:Bearer\\s+[A-Za-z0-9._~+/-]{16,}=*)");
    private final AIConversationRepository conversations;
    private final AIMessageRepository messages;
    private final AIMessagePlaceRepository messagePlaces;
    private final AIMessageChangeRepository messageChanges;
    private final AIConversationTurnRepository turns;
    private final Duration retention;
    private final Clock clock;
    private final TripRepository trips;
    private final UserRepository users;
    private final ReservationRepository reservations;
    private final TripAccessService access;
    public AIConversationService(AIConversationRepository conversations, AIMessageRepository messages,
            AIMessagePlaceRepository messagePlaces, AIMessageChangeRepository messageChanges, TripRepository trips, UserRepository users, ReservationRepository reservations,
            TripAccessService access, AIConversationTurnRepository turns,
            @Value("${app.ai.assistant.retention-seconds:86400}") long retentionSeconds, ObjectProvider<Clock> clocks) {
        if(retentionSeconds<1)throw new IllegalArgumentException("Conversation retention must be positive.");
        this.conversations=conversations;this.messages=messages;this.trips=trips;this.users=users;this.reservations=reservations;
        this.messagePlaces = messagePlaces;
        this.messageChanges = messageChanges;
        this.access=access;
        this.turns=turns;this.retention=Duration.ofSeconds(retentionSeconds);this.clock=clocks.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public Summary create(Long tripId,Long actorId,Long initialReservationId){
        var trip=tripId==null?null:trips.lockForMembershipChange(tripId).orElseThrow(AIConversationService::missing);
        if(tripId!=null)access.requireMembership(tripId,actorId);
        if(initialReservationId!=null && tripId==null)throw invalid("An initial booking requires an authorized initial trip.");
        var ref=initialReservationId==null?null:new ResourceReference(ConversationContext.ResourceType.BOOKING,initialReservationId);
        var context=new ConversationContext(1,ref,ref==null?List.of():List.of(ref));validateContext(tripId,actorId,context);
        var conversation=new AIConversation(users.getReferenceById(actorId),trip,context);
        return summary(conversations.saveAndFlush(conversation));
    }

    @Transactional(readOnly=true)
    public ConversationPage list(Long tripId,Long actorId,int page,int pageSize){
        if(tripId!=null)access.requireMembership(tripId,actorId);pageSize(pageSize);if(page<0)throw invalid("Page cannot be negative.");
        var result=conversations.findAvailable(tripId,actorId,clock.instant().minus(retention),clock.instant(),
                PageRequest.of(page,pageSize,Sort.by(Sort.Order.desc("updatedAt"),Sort.Order.desc("id"))));
        return new ConversationPage(result.stream().map(c->summary(c)).toList(),page,pageSize,result.getTotalElements(),result.hasNext());
    }

    @Transactional(readOnly=true)
    public Summary authorize(Long tripId,UUID id,Long actorId){return summary(owned(tripId,id,actorId,false));}

    @Transactional(readOnly=true)
    public Detail read(Long tripId,UUID id,Long actorId,long afterSequence,int pageSize){
        var conversation=owned(tripId,id,actorId,false);pageSize(pageSize);
        if(afterSequence<0)throw invalid("Message cursor cannot be negative.");
        var rows=messages.findByConversation_IdAndSequenceGreaterThanOrderBySequenceAsc(id,afterSequence,PageRequest.of(0,pageSize+1));
        var shown = rows.stream().limit(pageSize).toList();
        var places = savedPlaces(shown.stream().map(AIMessage::getId).toList());
        var changes = savedChanges(shown.stream().map(AIMessage::getId).toList());
        var visible = shown.stream().map(m -> message(m, places.getOrDefault(m.getId(), List.of()), changes.getOrDefault(m.getId(), List.of())))
                .toList();
        return new Detail(summary(conversation),visible,afterSequence,pageSize,
                visible.isEmpty()?afterSequence:visible.getLast().sequence(),rows.size()>pageSize);
    }

    /** The Google place IDs saved with one message of a conversation the actor owns. */
    @Transactional(readOnly=true)
    public List<String> messagePlaceIds(Long tripId,UUID id,Long actorId,long sequence){
        owned(tripId,id,actorId,false);
        var message=messages.findByConversation_IdAndSequence(id,sequence).orElseThrow(AIConversationService::missing);
        return savedPlaces(List.of(message.getId())).getOrDefault(message.getId(),List.of()).stream().map(AIMessagePlace::getPlaceId).toList();
    }

    /** Used by server code to save user messages. Clients cannot choose a message role through the API. */
    @Transactional public Message appendUserMessage(Long tripId,UUID id,Long actorId,
            String text){return append(tripId,id,actorId,AIMessage.Role.USER,text);}
    @Transactional public Message appendAssistantMessage(Long tripId,UUID id,Long actorId,
            String text){return append(tripId,id,actorId,AIMessage.Role.ASSISTANT,text);}

    @Transactional public Summary updateContext(Long tripId,UUID id,Long actorId,long expectedVersion,ConversationContext context){
        var conversation=owned(tripId,id,actorId,true);
        requireIdle(conversation);
        if(conversation.getVersion()!=expectedVersion)throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Conversation changed; reload its current context.");
        if(context!=null && context.historyAfterSequence()<conversation.getContext()
                .historyAfterSequence())throw invalid("Conversation history cutoff cannot move backwards.");
        validateContext(conversation.getInitialTripId(),actorId,context,conversation.getContext());conversation.changeContext(context);
        conversations.saveAndFlush(conversation);return summary(conversation);
    }

    private Message append(Long tripId,UUID id,Long actorId,AIMessage.Role role,String text){
        var conversation=owned(tripId,id,actorId,true);
        requireIdle(conversation);
        return appendOwned(conversation, role, text, List.of(), null, null, Map.of(), List.of(), null);
    }
    Message appendOwned(AIConversation conversation, AIMessage.Role role, String text, List<String> placeIds, String windowId,
            String startAt, Map<String, Integer> visitMinutes, List<AIMessageChange.Draft> drafts, String startPlaceId) {
        validateMessage(text);
        if (placeIds.size() > MAX_SAVED_PLACES || (role != AIMessage.Role.ASSISTANT && !placeIds.isEmpty()))
            throw invalid("Place IDs are not valid for this message.");
        var window = placeIds.isEmpty() ? null : windowId;
        var start = placeIds.isEmpty() ? null : startAt;
        var message = new AIMessage(conversation, conversation.allocateSequence(), role, text, window, start, startPlaceId);
        messages.saveAndFlush(message);
        conversations.saveAndFlush(conversation);
        var saved = new ArrayList<AIMessagePlace>();
        for (int i = 0; i < placeIds.size(); i++)
            saved.add(messagePlaces.saveAndFlush(new AIMessagePlace(message, i, placeIds.get(i), visitMinutes.get(placeIds.get(i)))));
        var savedChanges = new ArrayList<Change>();
        for (int i = 0; i < drafts.size(); i++)
            savedChanges.add(change(messageChanges.saveAndFlush(new AIMessageChange(message, i, drafts.get(i)))));
        return message(message, saved, savedChanges);
    }

    Map<Long, List<AIMessagePlace>> savedPlaces(Collection<Long> messageIds) {
        var byMessage = new HashMap<Long, List<AIMessagePlace>>();
        if (messageIds.isEmpty())
            return byMessage;
        for (var place : messagePlaces.findByMessage_IdInOrderByMessage_IdAscPositionAsc(messageIds))
            byMessage.computeIfAbsent(place.getMessageId(), id -> new ArrayList<>()).add(place);
        return byMessage;
    }
    // Looked up here so the message list shows each change with its current status.
    Map<Long, List<Change>> savedChanges(Collection<Long> messageIds) {
        var byMessage = new HashMap<Long, List<Change>>();
        if (messageIds.isEmpty())
            return byMessage;
        for (var change : messageChanges.findByMessage_IdInOrderByMessage_IdAscPositionAsc(messageIds))
            byMessage.computeIfAbsent(change.getMessageId(), id -> new ArrayList<>()).add(change(change));
        return byMessage;
    }
    static Change change(AIMessageChange c) {
        return new Change(c.getId(), c.getTripId(), c.getKind(), c.getItemId(), c.getPlaceId(), c.getDestinationId(), c.getStartAt(), c.getEndAt(),
                c.getTimeZone(), c.getStatus());
    }
    static void validateMessage(String text){
        if(text==null || text.isBlank() || text.length()>MAX_MESSAGE_LENGTH)throw invalid("Message must contain 1–16000 characters.");
        if(containsCredentials(text))throw invalid("Remove credentials or tokens before saving this message.");
    }
    static boolean containsCredentials(String text){return CREDENTIAL.matcher(text).find();}
    private static void requireIdle(AIConversation conversation){
        if(conversation.getActiveTurnId()!=null)throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A conversation turn is still running.");
    }
    AIConversation owned(Long tripId,UUID id,Long actorId,boolean write){
        // Trip-scoped routes keep their membership checks. User routes authorize conversation ownership independently.
        if(tripId!=null){
            if(write)trips.lockForMembershipChange(tripId).orElseThrow(AIConversationService::missing);
            access.requireMembership(tripId,actorId);
        }
        var conversation=(write?conversations.lockOwner(id,actorId):conversations.findByIdAndOwner_Id(id,
                actorId)).orElseThrow(AIConversationService::missing);
        if(tripId!=null && !tripId.equals(conversation.getInitialTripId()) || expired(conversation))throw missing();
        return conversation;
    }
    /** Locks only the owner's conversation for failure cleanup, including after a trip membership is removed. */
    AIConversation ownedForTurnCleanup(Long tripId,UUID id,Long actorId){
        var conversation=conversations.lockOwner(id,actorId).orElseThrow(AIConversationService::missing);
        if(tripId!=null && !tripId.equals(conversation.getInitialTripId()))throw missing();
        return conversation;
    }

    private boolean expired(AIConversation conversation){
        return !conversation.getUpdatedAt().isAfter(clock.instant().minus(retention))
                && !turns.existsByConversation_IdAndStatusAndExpiresAtAfter(conversation.getId(),AIConversationTurn.Status.RUNNING,
                        clock.instant());
    }
    @Transactional
    public int deleteExpiredBatch(){
        var ids=conversations.findExpiredIds(clock.instant().minus(retention),clock.instant(),PageRequest.of(0,100));
        int deleted=0;
        for(var id:ids){
            var conversation=conversations.lockById(id).orElse(null);
            if(conversation==null || !expired(conversation))continue;
            // Explicit order also works with JPA-created test schemas that lack PostgreSQL's cascade constraints.
            turns.deleteForConversation(id);messages.deleteForConversation(id);conversations.delete(conversation);deleted++;
        }
        conversations.flush();return deleted;
    }

    @Transactional
    public void deleteForTripMember(Long tripId,Long userId){
        for(var conversation:conversations.findByTrip_IdAndOwner_Id(tripId,userId,Pageable.unpaged())){
            turns.deleteForConversation(conversation.getId());messages.deleteForConversation(conversation.getId());
            conversations.delete(conversation);
        }
    }

    void validateContext(Long tripId,Long actorId,ConversationContext context){
        validateContext(tripId,actorId,context,null);
    }
    void validateContext(Long tripId,Long actorId,ConversationContext context,ConversationContext previous){
        if(context==null || context.version()!=1 || context.historyAfterSequence()<0
                || context.discussed().size()>ConversationContext.MAX_REFERENCES
                || new HashSet<>(context.discussed()).size()!=context.discussed().size()
                || references(context).size()>ConversationContext.MAX_REFERENCES)throw invalid("Invalid conversation resource context.");
        var working=context.workingSet();
        if(working!=null){
            if(working.group().size()>ConversationContext.MAX_REFERENCES
                    || new HashSet<>(working.group()).size()!=working.group().size())throw invalid("Invalid booking group.");
            var search=working.search();
            if(search!=null){
                var criteria=search.criteria();
                if(criteria==null || criteria.page()<0 || criteria.pageSize()<1 || criteria.pageSize()>100
                        || search.scope()==BookingScope.ALL_ACCESSIBLE_TRIPS
                                && search.tripId()!=null
                        || search.scope()==BookingScope.TRIP
                                && (search.tripId()==null || search.tripId()<=0))throw invalid("Invalid working search.");
                if(search.daySearch()!=null)try{search.daySearch().requireResolved();
                }catch(RuntimeException invalid){throw invalid("Invalid working search day.");}
                if(search.tripId()!=null
                        && !(previous!=null && previous.workingSet()!=null
                        && search.equals(previous.workingSet().search())))access.requireMembership(search.tripId(),actorId);
            }
        }
        if(context.pendingSearch()!=null && context.pendingSearch().daySearch()!=null){
            try{context.pendingSearch().daySearch().requireResolved();
            }catch(RuntimeException invalid){throw invalid("Invalid day search continuation.");}
        }
        if(context.pendingSearch()!=null && (context.pendingSearch().criteria()==null || context.pendingSearch().nextPage()<0
                || context.pendingSearch().previousTotalMatches()<0 || context.pendingSearch().tripId()!=null
                        && context.pendingSearch().tripId()<=0))throw invalid("Invalid search continuation.");
        if(context.pendingTripSearch()!=null && (context.pendingTripSearch().criteria()==null || context.pendingTripSearch().nextPage()<0
                || context.pendingTripSearch().previousTotalMatches()<0))throw invalid("Invalid trip search continuation.");
        if(context.discussedTripIds().size()>ConversationContext.MAX_REFERENCES
                || new HashSet<>(context.discussedTripIds()).size()!=context.discussedTripIds()
                        .size())throw invalid("Invalid trip references.");
        var tripIds=new LinkedHashSet<>(context.discussedTripIds());if(context.focusTripId()!=null)tripIds.add(context.focusTripId());
        if(tripIds.size()>ConversationContext.MAX_REFERENCES)throw invalid("Too many trip references.");
        for(var target:tripIds){if(target==null || target<=0)throw invalid("Invalid trip reference.");
        access.requireMembership(target,actorId);}
        for(var ref:references(context)){
            if(ref==null || ref.type()!=ConversationContext.ResourceType.BOOKING || ref.id()==null
                    || ref.id()<=0)throw invalid("Invalid conversation resource reference.");
            if(ref.tripId()!=null && ref.tripId()<=0)throw invalid("Invalid booking trip reference.");
            // Retain an already-established unavailable group identity so "both" never becomes a new subset.
            // It carries no facts, and every later read still checks current membership.
            boolean historicalGroup=previous!=null && previous.workingSet()!=null && previous.workingSet().group().contains(ref)
                    && working!=null && working.group().contains(ref) && !ref.equals(context.focus()) && !context.discussed().contains(ref);
            if(!bookingAvailable(tripId,ref,actorId) && !historicalGroup)throw missing();
        }
    }
    private Summary summary(AIConversation c){
        Long initialTrip=c.getInitialTripId();
        var states=new ArrayList<>(references(c.getContext()).stream().map(ref->new ReferenceState(bookingReference(initialTrip,ref),
                bookingAvailable(initialTrip,ref,c.getOwnerId())?Availability.AVAILABLE:Availability.UNAVAILABLE)).toList());
        var tripIds=new LinkedHashSet<>(c.getContext().discussedTripIds());
        if(c.getContext().focusTripId()!=null)tripIds.add(c.getContext().focusTripId());
        for(var target:tripIds)states.add(new ReferenceState(new ResourceReference(ConversationContext.ResourceType.TRIP,target),
                canAccessTrip(target,c.getOwnerId())?Availability.AVAILABLE:Availability.UNAVAILABLE));
        return new Summary(c.getId(),initialTrip,c.getCreatedAt(),c.getUpdatedAt(),c.getVersion(),c.getContext(),states,
                c.getActiveTurnId());
    }
    /** Old references without a trip remain tied to their original initial trip; never guess another association. */
    ResourceReference bookingReference(Long initialTrip,ResourceReference ref){
        return new ResourceReference(ref.type(),ref.id(),ref.tripId()!=null?ref.tripId():initialTrip);
    }
    private boolean bookingAvailable(Long initialTrip,ResourceReference ref,Long actor){
        Long target=bookingReference(initialTrip,ref).tripId();
        return target!=null && canAccessTrip(target,actor) && reservations.findByIdAndTrip_Id(ref.id(),target).isPresent();
    }
    boolean canAccessTrip(Long tripId,Long actorId){
        if(tripId==null)return false;
        try{access.requireMembership(tripId,actorId);return true;}catch(ResponseStatusException denied){return false;}
    }
    private static Set<ResourceReference> references(ConversationContext context){
        var refs=new LinkedHashSet<>(context.discussed());if(context.focus()!=null)refs.add(context.focus());
        if(context.workingSet()!=null)refs.addAll(context.workingSet().group());return refs;
    }
    static Message message(AIMessage m, List<AIMessagePlace> places, List<Change> changes) {
        var minutes = new LinkedHashMap<String, Integer>();
        for (var place : places)
            if (place.getVisitMinutes() != null)
                minutes.put(place.getPlaceId(), place.getVisitMinutes());
        return new Message(m.getId(), m.getSequence(), m.getRole(), m.getContent(), m.getCreatedAt(),
                places.stream().map(AIMessagePlace::getPlaceId).toList(), m.getPlacesWindowId(), m.getPlacesStartAt(),
                m.getPlacesStartPlaceId(), minutes, changes);
    }
    private static void pageSize(int size){if(size<1 || size>100)throw invalid("Page size must be between 1 and 100.");}
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,
            "Conversation or resource is unavailable.");}
    private static ResponseStatusException invalid(String text){return new ResponseStatusException(HttpStatus.BAD_REQUEST,text);}
}
