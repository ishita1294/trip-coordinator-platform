package com.ishita.tripcoordinatorplatform.auth;

import com.ishita.tripcoordinatorplatform.model.*;
import com.ishita.tripcoordinatorplatform.repository.TripMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.util.Set;

/**
 * Checks whether a user belongs to a trip and has the required role. The acting user ID must come from CurrentUser, not a requested
 * participant ID.
 */
@Service
public class TripAccessService {
    private final TripMemberRepository members;
    public TripAccessService(TripMemberRepository members) { this.members = members; }

    public void requireMembership(Long tripId, Long actorId) {
        if (!members.existsByTrip_IdAndUser_Id(tripId, actorId))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
    }

    public TripMember requireMember(Long tripId, Long actorId) {
        return members.findByTrip_IdAndUser_Id(tripId, actorId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
    }
    public TripMember requireEditor(Long tripId, Long actorId) {
        return requireRoles(tripId, actorId, Set.of(TripMemberRole.OWNER, TripMemberRole.EDITOR));
    }
    public TripMember requireOwner(Long tripId, Long actorId) {
        return requireRoles(tripId, actorId, Set.of(TripMemberRole.OWNER));
    }
    /** Conflicts are private to the member: only that member or the trip owner may see or resolve them. */
    public void requireSelfOrOwner(Long tripId, Long actorId, Long memberId) {
        TripMember actor = requireMember(tripId, actorId);
        TripMember target = members.findById(memberId)
                .filter(member -> member.getTrip().getId().equals(tripId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip member not found"));
        if (!actor.getId().equals(target.getId()) && actor.getRole() != TripMemberRole.OWNER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Trip role does not permit this action");
        }
    }
    private TripMember requireRoles(Long tripId, Long actorId, Set<TripMemberRole> allowed) {
        var member = requireMember(tripId, actorId);
        if (!allowed.contains(member.getRole())) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Trip role does not permit this action");
        return member;
    }
}
