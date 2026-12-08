package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.Activity;
import com.ishita.tripcoordinatorplatform.model.ActivityStatus;
import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.ItineraryItemFlexibility;
import com.ishita.tripcoordinatorplatform.model.ProposalVote;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripProposal;
import com.ishita.tripcoordinatorplatform.model.TripProposalStatus;
import com.ishita.tripcoordinatorplatform.model.TripProposalVote;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.notification.ProposalNotices;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.repository.TripProposalRepository;
import com.ishita.tripcoordinatorplatform.repository.TripProposalVoteRepository;
import com.ishita.tripcoordinatorplatform.request.CreateItineraryItemRequest;
import com.ishita.tripcoordinatorplatform.request.CreateTripProposalRequest;
import com.ishita.tripcoordinatorplatform.response.TripProposalResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Service
public class TripProposalService {

    private final TripAccessService access;
    private final TripMemberRepository members;
    private final TripProposalRepository proposals;
    private final TripProposalVoteRepository votes;
    private final ItineraryItemService itemService;
    private final ActivityService activities;
    private final DestinationRepository destinations;
    private final ProposalNotices notices;
    private final ItineraryPlaceNames placeNames;

    public TripProposalService(TripAccessService access, TripMemberRepository members, TripProposalRepository proposals,
                               TripProposalVoteRepository votes, ItineraryItemService itemService, ActivityService activities,
                               DestinationRepository destinations, ProposalNotices notices, ItineraryPlaceNames placeNames) {
        this.access = access;
        this.members = members;
        this.proposals = proposals;
        this.votes = votes;
        this.itemService = itemService;
        this.activities = activities;
        this.destinations = destinations;
        this.notices = notices;
        this.placeNames = placeNames;
    }

    @Transactional(readOnly = true)
    public List<TripProposalResponse> list(Long actorId, Long tripId) {
        TripMember me = access.requireMember(tripId, actorId);
        Map<Long, List<TripProposalVote>> votesByProposal = votes.findByProposal_Trip_Id(tripId).stream()
                .collect(Collectors.groupingBy(vote -> vote.getProposal().getId()));
        List<TripProposal> tripProposals = proposals.findByTrip_IdOrderByCreatedAtDesc(tripId);
        Map<String, String> names = placeNames.namesFor(tripProposals.stream()
                .filter(proposal -> proposal.getStatus() != TripProposalStatus.WITHDRAWN)
                .map(TripProposal::getGooglePlaceId).filter(Objects::nonNull).toList());
        return tripProposals.stream()
                .map(proposal -> describe(proposal, votesByProposal.getOrDefault(proposal.getId(), List.of()), me, names))
                .toList();
    }

    @Transactional
    public TripProposalResponse propose(Long actorId, Long tripId, CreateTripProposalRequest request) {
        TripMember me = access.requireMember(tripId, actorId);
        Trip trip = me.getTrip();
        if (trip.getTripType() != TripType.GROUP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Plans can only be proposed on group trips");
        }
        if (request.endDateTime().isBefore(request.startDateTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ItineraryItemService.REASON_END_BEFORE_START);
        }
        if (request.startDateTime().toLocalDate().isBefore(trip.getStartDate())
                || request.startDateTime().toLocalDate().isAfter(trip.getEndDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A plan must be within the trip dates");
        }

        TripProposal proposal = new TripProposal();
        proposal.setTrip(trip);
        proposal.setProposedBy(me);
        if (request.placeId() == null) {
            proposal.setTitle(request.title().strip());
        } else {
            Destination destination = destinations.findByIdAndTrip_Id(request.destinationId(), tripId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Choose one of this trip's destinations for the place"));
            // Google's place name is never stored, so the sent title is replaced.
            proposal.setTitle(ExplorePlanService.STOP_LABEL);
            proposal.setGooglePlaceId(request.placeId());
            proposal.setDestination(destination);
            proposal.setNote(ExplorePlanService.savedNote(request.warnings()));
        }
        proposal.setStartDateTime(request.startDateTime());
        proposal.setEndDateTime(request.endDateTime());
        proposal.setTimeZone(ItineraryItemService.checkedTimeZone(request.timeZone()));
        proposal.setDecideBy(request.decideBy());
        proposal.setCreatedAt(Instant.now());
        proposals.save(proposal);
        // The proposer is always a yes, so the counts and the voter list need no special case.
        votes.save(new TripProposalVote(proposal, me, ProposalVote.YES));

        notices.proposed(proposal, members.findByTrip_Id(tripId));
        return describe(proposal, me);
    }

    @Transactional
    public TripProposalResponse vote(Long actorId, Long tripId, Long proposalId, ProposalVote vote) {
        TripMember me = access.requireMember(tripId, actorId);
        TripProposal proposal = lockOpen(tripId, proposalId);
        if (proposal.getProposedBy().getId().equals(me.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your own proposal already counts as a yes");
        }
        TripProposalVote mine = votes.findByProposal_IdAndTripMember_Id(proposalId, me.getId()).orElse(null);
        if (mine == null) {
            mine = new TripProposalVote(proposal, me, vote);
        } else {
            mine.setVote(vote);
        }
        votes.save(mine);
        return describe(proposal, me);
    }

    @Transactional
    public TripProposalResponse withdraw(Long actorId, Long tripId, Long proposalId) {
        TripMember me = access.requireMember(tripId, actorId);
        TripProposal proposal = lockOpen(tripId, proposalId);
        if (!proposal.getProposedBy().getId().equals(me.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the person who proposed this can withdraw it");
        }
        close(proposal, TripProposalStatus.WITHDRAWN);
        return describe(proposal, me);
    }

    @Transactional
    public TripProposalResponse agree(Long actorId, Long tripId, Long proposalId) {
        TripMember owner = access.requireOwner(tripId, actorId);
        TripProposal proposal = lockOpen(tripId, proposalId);

        // No participants given: on a group trip the plan is created for every member.
        CreateItineraryItemRequest plan = new CreateItineraryItemRequest();
        plan.setTitle(proposal.getTitle());
        plan.setStartDateTime(proposal.getStartDateTime());
        plan.setEndDateTime(proposal.getEndDateTime());
        plan.setTimeZone(proposal.getTimeZone());
        plan.setFlexibility(ItineraryItemFlexibility.FLEXIBLE);
        if (proposal.getGooglePlaceId() != null) {
            Activity activity = ExplorePlanService.newStopActivity(proposal.getGooglePlaceId());
            activity.setDescription(proposal.getNote());
            Activity saved = activities.createActivity(tripId, proposal.getDestination().getId(), activity);
            saved.setStatus(ActivityStatus.PLANNED);
            plan.setActivityId(saved.getId());
        }
        ItineraryItem item = itemService.createItineraryItem(tripId, plan);

        proposal.setItineraryItem(item);
        close(proposal, TripProposalStatus.AGREED);
        notices.decided(proposal, members.findByTrip_Id(tripId));
        return describe(proposal, owner);
    }

    @Transactional
    public TripProposalResponse decline(Long actorId, Long tripId, Long proposalId) {
        TripMember owner = access.requireOwner(tripId, actorId);
        TripProposal proposal = lockOpen(tripId, proposalId);
        close(proposal, TripProposalStatus.DECLINED);
        notices.decided(proposal, members.findByTrip_Id(tripId));
        return describe(proposal, owner);
    }

    @Transactional
    public void removeMember(TripMember member) {
        List<TripProposal> theirProposals = proposals.findByProposedBy_Id(member.getId());
        for (TripProposal proposal : theirProposals) {
            votes.deleteAll(votes.findByProposal_Id(proposal.getId()));
        }
        votes.deleteAll(votes.findByTripMember_Id(member.getId()));
        proposals.deleteAll(theirProposals);
    }

    @Transactional
    public void deleteForTrip(Long tripId) {
        votes.deleteAll(votes.findByProposal_Trip_Id(tripId));
        proposals.deleteAll(proposals.findByTrip_IdOrderByCreatedAtDesc(tripId));
    }

    // The row lock makes two decisions on the same proposal wait for each other; the second one then sees it is closed.
    private TripProposal lockOpen(Long tripId, Long proposalId) {
        TripProposal proposal = proposals.findByIdAndTrip_Id(proposalId, tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Proposal not found"));
        if (proposal.getStatus() != TripProposalStatus.OPEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This proposal has already been closed");
        }
        return proposal;
    }

    private void close(TripProposal proposal, TripProposalStatus status) {
        proposal.setStatus(status);
        proposal.setDecidedAt(Instant.now());
    }

    private TripProposalResponse describe(TripProposal proposal, TripMember me) {
        return describe(proposal, votes.findByProposal_Id(proposal.getId()), me, Map.of());
    }

    private TripProposalResponse describe(TripProposal proposal, List<TripProposalVote> proposalVotes, TripMember me,
                                            Map<String, String> names) {
        List<TripProposalResponse.Voter> voters = proposalVotes.stream()
                .map(vote -> new TripProposalResponse.Voter(vote.getTripMember().getId(),
                        vote.getTripMember().getUser().getDisplayName(), vote.getVote()))
                .toList();
        int yes = (int) proposalVotes.stream().filter(vote -> vote.getVote() == ProposalVote.YES).count();
        ProposalVote myVote = proposalVotes.stream()
                .filter(vote -> vote.getTripMember().getId().equals(me.getId()))
                .map(TripProposalVote::getVote).findFirst().orElse(null);
        boolean needsDecision = proposal.getStatus() == TripProposalStatus.OPEN && proposal.getDecideBy() != null
                && LocalDate.now(ZoneId.of(proposal.getTimeZone())).isAfter(proposal.getDecideBy());
        TripMember proposer = proposal.getProposedBy();
        ItineraryItem item = proposal.getItineraryItem();
        return new TripProposalResponse(proposal.getId(), proposal.getTrip().getId(), proposal.getTitle(),
                proposal.getStartDateTime(), proposal.getEndDateTime(), proposal.getTimeZone(), proposal.getDecideBy(),
                proposal.getStatus(), needsDecision, proposer.getUser().getDisplayName(), proposer.getId().equals(me.getId()),
                yes, voters.size() - yes, myVote, voters, proposal.getCreatedAt(), proposal.getDecidedAt(),
                item == null ? null : item.getId(), proposal.getGooglePlaceId(),
                proposal.getGooglePlaceId() == null ? null : names.get(proposal.getGooglePlaceId()));
    }
}
