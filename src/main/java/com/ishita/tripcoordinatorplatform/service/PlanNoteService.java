package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.notification.MentionNotices;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class PlanNoteService {

    private final ItineraryItemRepository items;
    private final TripMemberRepository members;
    private final TripAccessService access;
    private final SharedPlanChanges sharedPlans;
    private final MentionNotices notices;

    public PlanNoteService(ItineraryItemRepository items, TripMemberRepository members, TripAccessService access,
                           SharedPlanChanges sharedPlans, MentionNotices notices) {
        this.items = items;
        this.members = members;
        this.access = access;
        this.sharedPlans = sharedPlans;
        this.notices = notices;
    }

    @Transactional
    public ItineraryItem save(Long actorId, Long tripId, Long itemId, String note) {
        TripMember author = access.requireMember(tripId, actorId);
        ItineraryItem item = items.findByIdAndItinerary_Trip_Id(itemId, tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Itinerary item not found"));
        if (!sharedPlans.isShared(item)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Notes are only for plans everyone is on");
        }
        String oldNote = item.getMemberNote();
        item.setMemberNote(Mentions.savedNote(note));
        notices.inPlanNote(item, author, Mentions.newlyMentioned(members.findByTrip_Id(tripId), author, oldNote, note));
        return item;
    }
}
