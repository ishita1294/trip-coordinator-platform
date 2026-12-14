package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.auth.TripAccessService;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService;
import com.ishita.tripcoordinatorplatform.model.Destination;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;
import com.ishita.tripcoordinatorplatform.model.Trip;
import com.ishita.tripcoordinatorplatform.model.TripMember;
import com.ishita.tripcoordinatorplatform.model.TripPoll;
import com.ishita.tripcoordinatorplatform.model.TripPollOption;
import com.ishita.tripcoordinatorplatform.model.TripPollStatus;
import com.ishita.tripcoordinatorplatform.model.TripPollVote;
import com.ishita.tripcoordinatorplatform.model.TripType;
import com.ishita.tripcoordinatorplatform.notification.MentionNotices;
import com.ishita.tripcoordinatorplatform.notification.PollNotices;
import com.ishita.tripcoordinatorplatform.repository.DestinationRepository;
import com.ishita.tripcoordinatorplatform.repository.ItineraryItemParticipantRepository;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import com.ishita.tripcoordinatorplatform.repository.TripPollOptionRepository;
import com.ishita.tripcoordinatorplatform.repository.TripPollRepository;
import com.ishita.tripcoordinatorplatform.repository.TripPollVoteRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import com.ishita.tripcoordinatorplatform.request.CreateTripPollRequest;
import com.ishita.tripcoordinatorplatform.response.TripPollResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class TripPollService {

    private static final Logger log = LoggerFactory.getLogger(TripPollService.class);
    private static final String TIME_PASSED = "That time has already passed.";

    private final TripAccessService access;
    private final TripRepository trips;
    private final TripMemberRepository members;
    private final TripPollRepository polls;
    private final TripPollOptionRepository options;
    private final TripPollVoteRepository votes;
    private final DestinationRepository destinations;
    private final PollNotices notices;
    private final ItineraryPlaceNames placeNames;
    private final FreeTogetherService freeTogether;
    private final SharedPlanService sharedPlans;
    private final ItineraryItemParticipantService participantService;
    private final ItineraryItemParticipantRepository participants;
    private final MentionNotices mentionNotices;
    private final TransactionTemplate transaction;

    public TripPollService(TripAccessService access, TripMemberRepository members, TripPollRepository polls,
                           TripPollOptionRepository options, TripPollVoteRepository votes, DestinationRepository destinations,
                           PollNotices notices, ItineraryPlaceNames placeNames, TripRepository trips,
                           FreeTogetherService freeTogether, SharedPlanService sharedPlans,
                           ItineraryItemParticipantService participantService, ItineraryItemParticipantRepository participants,
                           MentionNotices mentionNotices, PlatformTransactionManager manager) {
        this.access = access;
        this.trips = trips;
        this.members = members;
        this.polls = polls;
        this.options = options;
        this.votes = votes;
        this.destinations = destinations;
        this.notices = notices;
        this.placeNames = placeNames;
        this.freeTogether = freeTogether;
        this.sharedPlans = sharedPlans;
        this.participantService = participantService;
        this.participants = participants;
        this.mentionNotices = mentionNotices;
        this.transaction = new TransactionTemplate(manager);
    }

    @Transactional(readOnly = true)
    public List<TripPollResponse> list(Long actorId, Long tripId) {
        TripMember me = access.requireMember(tripId, actorId);
        // Polls first, so a poll created meanwhile can't show up without its options.
        List<TripPoll> tripPolls = polls.findByTrip_IdOrderByCreatedAtDesc(tripId);
        List<TripPollOption> tripOptions = options.findByPoll_Trip_IdOrderById(tripId);
        Map<Long, List<TripPollOption>> optionsByPoll = tripOptions.stream()
                .collect(Collectors.groupingBy(option -> option.getPoll().getId()));
        Map<Long, List<TripPollVote>> votesByPoll = votes.findByPoll_Trip_Id(tripId).stream()
                .collect(Collectors.groupingBy(vote -> vote.getPoll().getId()));
        // A closed poll only shows its winner until someone opens it, so the other names aren't looked up yet.
        Map<String, String> names = placeNames.namesFor(tripOptions.stream()
                .filter(option -> !isClosed(option.getPoll()) || option.isWinner())
                .map(TripPollOption::getGooglePlaceId).toList());
        return tripPolls.stream()
                .map(poll -> describe(poll, optionsByPoll.getOrDefault(poll.getId(), List.of()),
                        votesByPoll.getOrDefault(poll.getId(), List.of()), me, names))
                .toList();
    }

    /** One poll with the names of all its places. */
    @Transactional(readOnly = true)
    public TripPollResponse get(Long actorId, Long tripId, Long pollId) {
        TripMember me = access.requireMember(tripId, actorId);
        // Not findByIdAndTrip_Id, which locks the row.
        TripPoll poll = polls.findById(pollId)
                .filter(found -> found.getTrip().getId().equals(tripId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Poll not found"));
        List<TripPollOption> pollOptions = options.findByPoll_IdOrderById(pollId);
        Map<String, String> names = placeNames.namesFor(pollOptions.stream().map(TripPollOption::getGooglePlaceId).toList());
        return describe(poll, pollOptions, votes.findByPoll_Id(pollId), me, names);
    }

    @Transactional
    public TripPollResponse create(Long actorId, Long tripId, CreateTripPollRequest request) {
        TripMember me = access.requireMember(tripId, actorId);
        Trip trip = me.getTrip();
        if (trip.getTripType() != TripType.GROUP) {
            throw badRequest("Polls can only be started on group trips");
        }
        long places = request.options().stream().map(CreateTripPollRequest.Option::placeId).distinct().count();
        if (places != request.options().size() || places < 2 || places > 3) {
            throw badRequest("A poll needs 2 or 3 different places");
        }
        for (CreateTripPollRequest.Option option : request.options()) {
            checkTimes(trip, request.windowStart(), option);
        }
        String timeZone = ItineraryItemService.checkedTimeZone(request.timeZone());
        Instant windowStartsAt = request.windowStart().atZone(ZoneId.of(timeZone)).toInstant();
        if (!request.decideBy().isAfter(Instant.now())) {
            throw badRequest("The decide-by time has to be in the future");
        }
        if (!request.decideBy().isBefore(windowStartsAt)) {
            throw badRequest("The decide-by time has to be before the free time starts");
        }
        Destination destination = destinations.findByIdAndTrip_Id(request.destinationId(), tripId)
                .orElseThrow(() -> badRequest("Choose one of this trip's destinations for the places"));
        List<TripMember> tripMembers = members.findByTrip_Id(tripId);
        List<TripMember> mentioned = Mentions.mentioned(tripMembers, me, request.note());

        TripPoll poll = new TripPoll();
        poll.setTrip(trip);
        poll.setCreatedBy(me);
        poll.setDestination(destination);
        poll.setTimeZone(timeZone);
        poll.setWindowStartsAt(windowStartsAt);
        poll.setDecideBy(request.decideBy());
        poll.setNote(Mentions.savedNote(request.note()));
        poll.setCreatedAt(Instant.now());
        polls.save(poll);
        List<TripPollOption> saved = options.saveAll(request.options().stream()
                .map(option -> new TripPollOption(poll, option.placeId(), option.startDateTime(), option.endDateTime(),
                        ExplorePlanService.savedNote(option.warnings())))
                .toList());

        notices.created(poll, tripMembers);
        mentionNotices.inPollNote(poll, mentioned);
        return describe(poll, saved, List.of(), me, Map.of());
    }

    @Transactional
    public TripPollResponse vote(Long actorId, Long tripId, Long pollId, Long optionId, boolean none) {
        TripMember me = access.requireMember(tripId, actorId);
        if ((optionId != null) == none) {
            throw badRequest("Choose one of the places or \"none of these work\"");
        }
        TripPoll poll = polls.findByIdAndTrip_Id(pollId, tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Poll not found"));
        // The deadline counts even before the poll has been closed.
        if (poll.getStatus() != TripPollStatus.OPEN || !poll.getDecideBy().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Voting on this poll has closed");
        }
        TripPollOption option = optionId == null ? null : options.findByIdAndPoll_Id(optionId, pollId)
                .orElseThrow(() -> badRequest("That place isn't part of this poll"));
        TripPollVote mine = votes.findByPoll_IdAndTripMember_Id(pollId, me.getId()).orElse(null);
        if (mine == null) {
            mine = new TripPollVote(poll, me, option);
        } else {
            mine.setOption(option);
        }
        votes.save(mine);
        return describe(poll, options.findByPoll_IdOrderById(pollId), votes.findByPoll_Id(pollId), me, Map.of());
    }

    @Transactional
    public TripPollResponse close(Long actorId, Long tripId, Long pollId) {
        // The trip lock comes first, before anything about the member or the poll is read.
        trips.lockForMembershipChange(tripId);
        TripMember me = access.requireMember(tripId, actorId);
        TripPoll poll = requireCreator(me, tripId, pollId);
        if (poll.getStatus() != TripPollStatus.OPEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This poll has already been closed");
        }
        decide(poll);
        return describe(poll, options.findByPoll_IdOrderById(pollId), votes.findByPoll_Id(pollId), me, Map.of());
    }

    @Transactional
    public TripPollResponse pick(Long actorId, Long tripId, Long pollId, Long optionId) {
        trips.lockForMembershipChange(tripId);
        TripMember me = access.requireMember(tripId, actorId);
        TripPoll poll = requireCreator(me, tripId, pollId);
        if (poll.getStatus() != TripPollStatus.TIED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This poll isn't waiting for a pick");
        }
        List<TripPollOption> pollOptions = options.findByPoll_IdOrderById(pollId);
        List<TripPollVote> pollVotes = votes.findByPoll_Id(pollId);
        TripPollOption picked = mostVoted(pollOptions, pollVotes).stream()
                .filter(option -> option.getId().equals(optionId))
                .findFirst().orElseThrow(() -> badRequest("Pick one of the tied places"));
        addWinner(poll, picked);
        return describe(poll, pollOptions, pollVotes, me, Map.of());
    }

    @Transactional
    public TripPollResponse join(Long actorId, Long tripId, Long pollId) {
        trips.lockForMembershipChange(tripId);
        TripMember me = access.requireMember(tripId, actorId);
        TripPoll poll = polls.findByIdAndTrip_Id(pollId, tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Poll not found"));
        if (poll.getItineraryItem() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This poll has no plan to join");
        }
        if (hasStarted(poll)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That plan has already started");
        }
        participantService.addParticipant(tripId, poll.getItineraryItem().getId(), me.getId());
        return describe(poll, options.findByPoll_IdOrderById(pollId), votes.findByPoll_Id(pollId), me, Map.of());
    }

    /** Polls past their deadline, and tied polls nobody picked before the free time started. */
    @Transactional(readOnly = true)
    public List<TripPoll> findDue() {
        Instant now = Instant.now();
        List<TripPoll> due = new ArrayList<>(polls.findByStatusAndDecideByLessThanEqual(TripPollStatus.OPEN, now));
        due.addAll(polls.findByStatusAndWindowStartsAtLessThanEqual(TripPollStatus.TIED, now));
        return due;
    }

    /** Closes every due poll, one transaction each, and returns how many could not be closed. */
    public int closeDuePolls() {
        int failed = 0;
        for (TripPoll poll : findDue()) {
            try {
                transaction.executeWithoutResult(status -> closeIfDue(poll.getTrip().getId(), poll.getId()));
            } catch (RuntimeException problem) {
                log.warn("Could not close poll {}", poll.getId(), problem);
                failed++;
            }
        }
        return failed;
    }

    @Transactional
    public void closeIfDue(Long tripId, Long pollId) {
        trips.lockForMembershipChange(tripId);
        // Read again under the lock: the creator may have closed it, or left, since it was found.
        TripPoll poll = polls.findByIdAndTrip_Id(pollId, tripId).orElse(null);
        if (poll == null) {
            return;
        }
        Instant now = Instant.now();
        if (poll.getStatus() == TripPollStatus.OPEN && !poll.getDecideBy().isAfter(now)) {
            decide(poll);
        } else if (poll.getStatus() == TripPollStatus.TIED && !poll.getWindowStartsAt().isAfter(now)) {
            poll.setNotAddedReason(TIME_PASSED);
            finish(poll, TripPollStatus.NOT_ADDED);
        }
    }

    /** Returns the tied polls that lose a vote, to be recounted once the member is gone. */
    @Transactional
    public List<TripPoll> removeMember(TripMember member) {
        List<TripPollVote> theirVotes = votes.findByTripMember_Id(member.getId());
        List<TripPoll> tied = theirVotes.stream()
                .map(TripPollVote::getPoll)
                .filter(poll -> poll.getStatus() == TripPollStatus.TIED && !poll.getCreatedBy().getId().equals(member.getId()))
                .toList();
        votes.deleteAll(theirVotes);
        for (TripPoll poll : polls.findByCreatedBy_Id(member.getId())) {
            votes.deleteAll(votes.findByPoll_Id(poll.getId()));
            options.deleteAll(options.findByPoll_IdOrderById(poll.getId()));
            polls.delete(poll);
        }
        return tied;
    }

    @Transactional
    public void recount(TripPoll poll) {
        decide(poll);
    }

    @Transactional
    public void deleteForTrip(Long tripId) {
        votes.deleteAll(votes.findByPoll_Trip_Id(tripId));
        options.deleteAll(options.findByPoll_Trip_IdOrderById(tripId));
        polls.deleteAll(polls.findByTrip_IdOrderByCreatedAtDesc(tripId));
    }

    private static boolean hasStarted(TripPoll poll) {
        ItineraryItem item = poll.getItineraryItem();
        // The plan may have been edited since, so its own time counts.
        String zone = item.getTimeZone() != null ? item.getTimeZone() : poll.getTimeZone();
        return !item.getStartDateTime().atZone(ZoneId.of(zone)).toInstant().isAfter(Instant.now());
    }

    private static boolean isClosed(TripPoll poll) {
        return poll.getStatus() != TripPollStatus.OPEN && poll.getStatus() != TripPollStatus.TIED;
    }

    private TripPoll requireCreator(TripMember me, Long tripId, Long pollId) {
        TripPoll poll = polls.findByIdAndTrip_Id(pollId, tripId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Poll not found"));
        if (!poll.getCreatedBy().getId().equals(me.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the person who started this poll can do that");
        }
        return poll;
    }

    private void decide(TripPoll poll) {
        List<TripPollVote> pollVotes = votes.findByPoll_Id(poll.getId());
        List<TripPollOption> leaders = mostVoted(options.findByPoll_IdOrderById(poll.getId()), pollVotes);
        int topVotes = voters(pollVotes, leaders.getFirst().getId()).size();
        // This also covers a poll nobody voted in.
        if (voters(pollVotes, null).size() >= topVotes) {
            finish(poll, TripPollStatus.NO_WINNER);
        } else if (leaders.size() > 1) {
            poll.setStatus(TripPollStatus.TIED);
            notices.tied(poll);
        } else {
            addWinner(poll, leaders.getFirst());
        }
    }

    private static List<TripPollOption> mostVoted(List<TripPollOption> pollOptions, List<TripPollVote> pollVotes) {
        int top = pollOptions.stream().mapToInt(option -> voters(pollVotes, option.getId()).size()).max().orElseThrow();
        return pollOptions.stream().filter(option -> voters(pollVotes, option.getId()).size() == top).toList();
    }

    private void addWinner(TripPoll poll, TripPollOption winner) {
        winner.setWinner(true);
        Set<Long> votedNone = votedNone(poll);
        List<TripMember> going = members.findByTrip_Id(poll.getTrip().getId()).stream()
                .filter(member -> !votedNone.contains(member.getId()))
                .toList();
        String problem = whyItNoLongerFits(poll, winner, going);
        if (problem != null) {
            poll.setNotAddedReason(problem);
            finish(poll, TripPollStatus.NOT_ADDED);
            return;
        }
        ItineraryItem item = sharedPlans.add(poll.getTrip().getId(), new SharedPlanService.SharedPlan(ExplorePlanService.STOP_LABEL,
                winner.getStartDateTime(), winner.getEndDateTime(), poll.getTimeZone(), winner.getGooglePlaceId(),
                poll.getDestination().getId(), winner.getNote(), going.stream().map(TripMember::getId).toList()));
        poll.setItineraryItem(item);
        finish(poll, TripPollStatus.ADDED);
    }

    /** Null if everyone going is still free for the whole visit. */
    private String whyItNoLongerFits(TripPoll poll, TripPollOption option, List<TripMember> going) {
        Instant now = Instant.now();
        ZoneId zone = ZoneId.of(poll.getTimeZone());
        Instant start = option.getStartDateTime().atZone(zone).toInstant();
        Instant end = option.getEndDateTime().atZone(zone).toInstant();
        if (!start.isAfter(now)) {
            return TIME_PASSED;
        }
        Set<Long> goingUserIds = going.stream().map(member -> member.getUser().getId()).collect(Collectors.toSet());
        List<FreeTogetherService.Day> days = freeTogether.forMembers(poll.getCreatedBy().getUser().getId(), poll.getTrip().getId(),
                goingUserIds, now);
        // All days are searched because a window can run past midnight.
        if (days.stream().anyMatch(day -> everyoneFree(day, start, end))) {
            return null;
        }
        boolean unknown = days.stream()
                .anyMatch(day -> day.date().equals(option.getStartDateTime().toLocalDate()) && !day.cantTell().isEmpty());
        return unknown ? "Couldn't check everyone's free time that day." : "Not everyone is free then any more.";
    }

    private static boolean everyoneFree(FreeTogetherService.Day day, Instant start, Instant end) {
        return day.windows().stream().anyMatch(window -> window.freeCount() == day.memberCount()
                && !window.localStart().atZone(ZoneId.of(day.timeZone())).toInstant().isAfter(start)
                && !window.localEnd().atZone(ZoneId.of(day.timeZone())).toInstant().isBefore(end));
    }

    private void finish(TripPoll poll, TripPollStatus status) {
        poll.setStatus(status);
        poll.setClosedAt(Instant.now());
        notices.closed(poll, members.findByTrip_Id(poll.getTrip().getId()), votedNone(poll));
    }

    private Set<Long> votedNone(TripPoll poll) {
        return votes.findByPoll_Id(poll.getId()).stream()
                .filter(vote -> vote.getOption() == null)
                .map(vote -> vote.getTripMember().getId())
                .collect(Collectors.toSet());
    }

    private void checkTimes(Trip trip, LocalDateTime windowStart, CreateTripPollRequest.Option option) {
        if (option.endDateTime().isBefore(option.startDateTime())) {
            throw badRequest(ItineraryItemService.REASON_END_BEFORE_START);
        }
        if (option.startDateTime().isBefore(windowStart)) {
            throw badRequest("A place can't start before the free time does");
        }
        if (option.startDateTime().toLocalDate().isBefore(trip.getStartDate())
                || option.startDateTime().toLocalDate().isAfter(trip.getEndDate())) {
            throw badRequest("A plan must be within the trip dates");
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private TripPollResponse describe(TripPoll poll, List<TripPollOption> pollOptions, List<TripPollVote> pollVotes,
                                      TripMember me, Map<String, String> names) {
        List<TripPollResponse.Option> described = pollOptions.stream()
                .map(option -> new TripPollResponse.Option(option.getId(), option.getGooglePlaceId(),
                        names.get(option.getGooglePlaceId()), option.getStartDateTime(), option.getEndDateTime(),
                        voters(pollVotes, option.getId()), option.isWinner()))
                .toList();
        TripPollVote mine = pollVotes.stream()
                .filter(vote -> vote.getTripMember().getId().equals(me.getId()))
                .findFirst().orElse(null);
        Long myOptionId = mine == null || mine.getOption() == null ? null : mine.getOption().getId();
        TripMember creator = poll.getCreatedBy();
        ItineraryItem item = poll.getItineraryItem();
        boolean canJoin = item != null && mine != null && mine.getOption() == null && !hasStarted(poll)
                && !participants.existsByItineraryItem_IdAndTripMember_Id(item.getId(), me.getId());
        return new TripPollResponse(poll.getId(), poll.getTrip().getId(), poll.getTimeZone(), poll.getDecideBy(), poll.getStatus(),
                creator.getUser().getDisplayName(), creator.getId().equals(me.getId()), mine != null, myOptionId,
                described, voters(pollVotes, null), poll.getCreatedAt(), poll.getNotAddedReason(),
                item == null ? null : item.getId(), canJoin, poll.getNote());
    }

    private static List<TripPollResponse.Voter> voters(List<TripPollVote> pollVotes, Long optionId) {
        return pollVotes.stream()
                .filter(vote -> Objects.equals(vote.getOption() == null ? null : vote.getOption().getId(), optionId))
                .map(vote -> new TripPollResponse.Voter(vote.getTripMember().getId(),
                        vote.getTripMember().getUser().getDisplayName()))
                .toList();
    }
}
