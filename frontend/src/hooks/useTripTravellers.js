import { useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';

const FRESH_MEMBERS_MS = 60000;

/** `membersTrip` is the trip the members belong to, so callers can ignore a list still for the previous trip. */
export function useTripTravellers(tripId, actorId, initialMembers, observedAt, { onStart, onLoaded, onError }) {
  const [members, setMembers] = useState([]);
  const [userId, setUserId] = useState('');
  const membersTrip = useRef(null);

  useEffect(() => {
    const isNew = onStart();
    if (isNew) {
      membersTrip.current = null;
      setUserId('');
      setMembers([]);
    }
    const controller = new AbortController();
    function acceptMembers(data) {
      if (controller.signal.aborted) return;
      membersTrip.current = tripId;
      setMembers(data);
      setUserId(onLoaded(data, isNew));
    }
    if (Array.isArray(initialMembers) && Date.now() - observedAt < FRESH_MEMBERS_MS) acceptMembers(initialMembers);
    else
      apiFetch(`/api/trips/${tripId}/members`, { signal: controller.signal })
        .then(async response => {
          if (!response.ok) throw new Error('Unable to load trip members.');
          return response.json();
        })
        .then(acceptMembers)
        .catch(failure => {
          if (!controller.signal.aborted) onError(failure.message);
        });
    return () => controller.abort();
  }, [tripId, actorId, initialMembers, observedAt]);

  return { members, userId, setUserId, membersTrip };
}
