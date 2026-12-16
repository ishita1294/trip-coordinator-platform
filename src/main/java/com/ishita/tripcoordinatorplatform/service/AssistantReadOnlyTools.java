package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.*;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Error;
import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
public class AssistantReadOnlyTools {
    private final CurrentUser current;
    private final AIConversationService conversations;
    private final BookingDiscoveryService discovery;
    private final TripDiscoveryService trips;
    private final BookingInformationService information;
    private final AssistantExploreSearch explore;
    private final AssistantItineraryRead itinerary;
    public AssistantReadOnlyTools(CurrentUser current,AIConversationService conversations,
            BookingDiscoveryService discovery,BookingInformationService information,TripDiscoveryService trips,
            AssistantExploreSearch explore,AssistantItineraryRead itinerary){
        this.current=current;this.conversations=conversations;this.discovery=discovery;this.information=information;this.trips=trips;
        this.explore = explore;
        this.itinerary = itinerary;
    }
    public Result execute(Long tripId,UUID conversationId,Call call){
        try {
            Long actor=current.require().getId();
            var conversation = conversations.authorize(tripId, conversationId, actor);
            if(call==null)return new Failure(Error.INVALID_ARGUMENT,"A supported read operation is required.");
            if (call instanceof ExploreSearch search)
                return explore.search(conversation.tripId(), actor, conversationId, search);
            if (call instanceof ExploreGroup group)
                return explore.searchGroup(conversation.tripId(), actor, conversationId, group);
            if (call instanceof ReadItinerary read)
                return itinerary.read(conversation.tripId(), actor, read);
            if(call instanceof DiscoverTrips search){
                if(search.criteria()==null)return new Failure(Error.INVALID_ARGUMENT,"Structured trip search arguments are required.");
                return new Trips(trips.search(actor,search.criteria()));
            }
            if(call instanceof DiscoverBookings search && search.scope()==BookingScope.ALL_ACCESSIBLE_TRIPS){
                if(search.tripId()!=null)return new Failure(Error.INVALID_ARGUMENT,"All-trip discovery must not specify a trip ID.");
                return discover(tripId,conversationId,search,search.daySearch()==null?discovery.searchAccessible(search.criteria(),actor)
                        :discovery.searchDay(null,search.criteria(),actor,search.daySearch()),null);
            }
            Long requested=call instanceof DiscoverBookings search?search.tripId():((ReadBooking)call).tripId();
            Long target=requested!=null?requested:tripId;
            if(target==null || target<=0)return new Failure(Error.INVALID_ARGUMENT,"Booking tools require an explicit trip ID.");
            return switch(call){
                case DiscoverTrips ignored -> throw new IllegalStateException("Trip discovery was already handled.");
                case ExploreSearch ignored -> throw new IllegalStateException("Explore search was already handled.");
                case ExploreGroup ignored -> throw new IllegalStateException("Group explore search was already handled.");
                case ReadItinerary ignored -> throw new IllegalStateException("Itinerary read was already handled.");
                case DiscoverBookings search -> discover(tripId,conversationId,search,
                        search.daySearch()==null?discovery.search(target,search.criteria(),actor)
                        :discovery.searchDay(target,search.criteria(),actor,search.daySearch()),target);
                case ReadBooking read -> {
                    if(read.reservationId()==null || read.reservationId()<=0)
                        yield new Failure(Error.INVALID_ARGUMENT,"A valid reservation ID is required.");
                    yield new Information(information.read(target,read.reservationId(),actor),target);
                }
            };
        } catch(ResponseStatusException e){
            return switch(e.getStatusCode().value()){
                case 400 -> new Failure(Error.INVALID_ARGUMENT,"Invalid structured tool arguments.");
                case 401,403 -> new Failure(Error.FORBIDDEN,"This read operation is not authorized.");
                case 404 -> new Failure(Error.NOT_FOUND,"Conversation or booking is unavailable.");
                case 409 -> new Failure(Error.CONFLICT,"The requested state changed; review it again.");
                case 429 -> new Failure(Error.LIMIT_REACHED,"Too many searches right now; try again later.");
                default -> new Failure(Error.UNAVAILABLE,"This read operation is unavailable.");
            };
        } catch(DataAccessException e){return new Failure(Error.UNAVAILABLE,"This read operation is unavailable.");}
    }
    private Discovery discover(Long initialTripId,UUID conversationId,DiscoverBookings search,
            BookingDiscoveryResult result,Long tripId){
        if(!search.includeDetails())return new Discovery(result,tripId,List.of());
        var details=new ArrayList<BookingDetail>();
        // Enrich only this page. Each read repeats the existing conversation, trip and source checks.
        for(var candidate:result.candidates()){
            Long target=candidate.tripId()!=null?candidate.tripId():tripId;
            var read=execute(initialTripId,conversationId,new ReadBooking(candidate.reservationId(),target));
            if(read instanceof Information info)details.add(new BookingDetail(candidate.reservationId(),target,info.value(),null));
            else if(read instanceof Failure failure)details.add(new BookingDetail(candidate.reservationId(),target,null,failure));
            else throw new IllegalStateException("Unexpected booking information result");
        }
        return new Discovery(result,tripId,details);
    }

}
