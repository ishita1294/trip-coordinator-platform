package com.ishita.tripcoordinatorplatform.service;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lists only trips with a current membership for the authenticated user. Filters are structured, not natural language. */
@Service
public class TripDiscoveryService {
    public record Criteria(Long tripId,String name,LocalDate date,LocalDate fromDate,LocalDate toDate,Integer page,Integer pageSize){
        public Criteria {page=page==null?0:page;pageSize=pageSize==null?25:pageSize;}
        @JsonAnySetter public void unknown(String key,Object value){throw new IllegalArgumentException("Unsupported trip search field.");}
    }
    public enum Status { UNIQUE, AMBIGUOUS, NO_MATCH, INVALID_CRITERIA }
    public record Candidate(Long tripId,String name,LocalDate startDate,LocalDate endDate,TripType type,TripStatus status) {}
    public record Result(Status status,List<Candidate> candidates,long totalMatches,int page,int pageSize,long totalPages,
            boolean hasMore) {}
    private final TripRepository trips;
    public TripDiscoveryService(TripRepository trips){this.trips=trips;}
    @Transactional(readOnly=true)
    public Result search(Long actor,Criteria criteria){
        var c=criteria==null?new Criteria(null,null,null,null,null,null,null):criteria;
        if(actor==null || c.page()<0 || c.pageSize()<1 || c.pageSize()>100 || c.tripId()!=null && c.tripId()<=0
                || c.name()!=null && c.name().length()>255 || c.date()!=null && (c.fromDate()!=null || c.toDate()!=null)
                || c.fromDate()!=null && c.toDate()!=null && c.fromDate().isAfter(c.toDate()))
            return new Result(Status.INVALID_CRITERIA,List.of(),0,0,25,0,false);
        var from=c.date()!=null?c.date():c.fromDate();var to=c.date()!=null?c.date():c.toDate();
        var matches=trips.findForMember(actor).stream()
                .filter(t->c.tripId()==null || c.tripId().equals(t.getId()))
                .filter(t->c.name()==null || c.name().isBlank()
                        || t.getName().toLowerCase(Locale.ROOT).contains(c.name().strip().toLowerCase(Locale.ROOT)))
                .filter(t->from==null || t.getEndDate()!=null && !t.getEndDate().isBefore(from))
                .filter(t->to==null || t.getStartDate()!=null && !t.getStartDate().isAfter(to))
                .sorted(Comparator.comparing(Trip::getId)).toList();
        long offset=(long)c.page()*c.pageSize();
        var candidates=matches.stream().skip(offset).limit(c.pageSize()).map(t->new Candidate(t.getId(),t.getName(),t.getStartDate(),
                t.getEndDate(),t.getTripType(),t.getStatus())).toList();
        var status=matches.isEmpty()?Status.NO_MATCH:matches.size()==1?Status.UNIQUE:Status.AMBIGUOUS;
        return new Result(status,candidates,matches.size(),c.page(),c.pageSize(),(matches.size()+(long)c.pageSize()-1)/c.pageSize(),
                offset+candidates.size()<matches.size());
    }
}
