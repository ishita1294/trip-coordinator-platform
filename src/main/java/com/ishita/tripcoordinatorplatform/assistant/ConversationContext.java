package com.ishita.tripcoordinatorplatform.assistant;

import java.util.List;

/**
 * Remembers resource references and search progress for follow-up questions. Each reference still
 * requires current authorization.
 */
public record ConversationContext(int version, ResourceReference focus, List<ResourceReference> discussed, PendingSearch pendingSearch,
        Long focusTripId, List<Long> discussedTripIds, PendingTripSearch pendingTripSearch, Long historyAfterSequence,
        @com.fasterxml.jackson.annotation.JsonInclude(
        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) WorkingSet workingSet) {
    public static final int MAX_REFERENCES=20;
    public static final int MAX_PRELOADED_GROUP=5;
    public enum ResourceType { BOOKING, TRIP }
    public record ResourceReference(ResourceType type, Long id, Long tripId) {
        public ResourceReference(ResourceType type,Long id){this(type,id,null);}
    }
    public record PendingSearch(com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria criteria,int nextPage,
            long previousTotalMatches,Long tripId,ReadOnlyAssistantTool.BookingScope scope,
            com.ishita.tripcoordinatorplatform.request.BookingDaySearch daySearch) {
        public PendingSearch(com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria criteria,int nextPage,
                long previousTotalMatches,Long tripId,
                ReadOnlyAssistantTool.BookingScope scope){this(criteria,nextPage,previousTotalMatches,tripId,scope,null);}
        public PendingSearch { scope=scope==null?ReadOnlyAssistantTool.BookingScope.TRIP:scope; }
        public PendingSearch(com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria criteria,int nextPage,
                long previousTotalMatches,
                Long tripId){this(criteria,nextPage,previousTotalMatches,tripId,ReadOnlyAssistantTool.BookingScope.TRIP);}
        public PendingSearch(com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria criteria,int nextPage,
                long previousTotalMatches){this(criteria,nextPage,previousTotalMatches,null);}
    }
    public record PendingTripSearch(com.ishita.tripcoordinatorplatform.service.TripDiscoveryService.Criteria criteria,int nextPage,
            long previousTotalMatches) {}
    /** Historical identities, not cached facts or an authorization grant. Search membership is separate. */
    public record WorkingSet(List<ResourceReference> group, BookingSearch search) {
        public WorkingSet { group=group==null?List.of():List.copyOf(group); }
    }
    /** Keeps the original page and resolved day, even after the search has no further pages. */
    public record BookingSearch(com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria criteria,
            Long tripId,ReadOnlyAssistantTool.BookingScope scope,com.ishita.tripcoordinatorplatform.request.BookingDaySearch daySearch) {
        public BookingSearch { scope=scope==null?ReadOnlyAssistantTool.BookingScope.TRIP:scope; }
    }
    public ConversationContext(int version,ResourceReference focus,List<ResourceReference> discussed,PendingSearch pendingSearch,
            Long focusTripId,List<Long> discussedTripIds,PendingTripSearch pendingTripSearch,Long historyAfterSequence){
        this(version,focus,discussed,pendingSearch,focusTripId,discussedTripIds,pendingTripSearch,historyAfterSequence,null);
    }
    public ConversationContext(int version,ResourceReference focus,List<ResourceReference> discussed,PendingSearch pendingSearch,
            Long focusTripId,List<Long> discussedTripIds,PendingTripSearch pendingTripSearch){
        this(version,focus,discussed,pendingSearch,focusTripId,discussedTripIds,pendingTripSearch,0L);
    }
    public ConversationContext withHistoryAfter(long sequence){
        return new ConversationContext(version,focus,discussed,pendingSearch,focusTripId,discussedTripIds,pendingTripSearch,sequence,
                workingSet);
    }
    public ConversationContext(int version,ResourceReference focus,List<ResourceReference> discussed,PendingSearch pendingSearch,
            Long focusTripId,List<Long> discussedTripIds){this(version,focus,discussed,pendingSearch,focusTripId,discussedTripIds,null);}
    public ConversationContext {
        historyAfterSequence=historyAfterSequence==null?0L:historyAfterSequence;
        discussed=discussed==null?List.of():List.copyOf(discussed);
        discussedTripIds=discussedTripIds==null?List.of():List.copyOf(discussedTripIds);
    }
    public ConversationContext(int version,ResourceReference focus,List<ResourceReference> discussed,PendingSearch pendingSearch){
        this(version,focus,discussed,pendingSearch,null,List.of());
    }
    public ConversationContext(int version,ResourceReference focus,List<ResourceReference> discussed){this(version,focus,discussed,null);}
    public static ConversationContext empty(){return new ConversationContext(1,null,List.of());}
}
