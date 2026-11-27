export function meetingPointResolved(status, commitment) {
  return status === 'READY' && Boolean(commitment?.destination);
}

/**
 * What step 3 should show for the next stop's meeting point:
 * KNOWN    - the place is already known (an activity added from Explore is saved with its Google place), so nothing is asked;
 * CHECKING - the server has not looked the place up yet (or is doing so now), so we wait instead of asking;
 * ASK      - the place really could not be worked out, so the traveller is asked to choose it.
 */
export function meetingPointState({ status, commitment, lookupStatus }) {
  if (status === 'READY' && commitment?.destination && commitment.destinationSource === 'SAVED_PLACE') return 'KNOWN';
  if (status === 'CONTEXT_LOOKUP_REQUIRED' || lookupStatus === 'CHECKING') return 'CHECKING';
  return 'ASK';
}

/**
 * True when the meeting point of the window's next stop still has to be looked up: it is not already worked out for that stop, it has
 * not been checked, and a lookup for it has not been started yet. The lookup is one place-details call, started automatically so the
 * traveller is never made to open the list just to get an activity's saved place.
 */
export function shouldResolveMeetingPoint({ itemId, status, commitment, checkedFor, requestedFor }) {
  if (!itemId || checkedFor === itemId || requestedFor === itemId) return false;
  const worked = commitment?.itineraryItemId === itemId && meetingPointResolved(status, commitment);
  return !worked;
}

/**
 * The small developer-only line under step 3, or null when there is no status yet (for example before any window is chosen),
 * so it never shows "status: undefined".
 */
export function statusLine(status, from) {
  return status == null ? null : `status: ${status} (from ${from})`;
}

/**
 * The status step 3 should use for the selected window's next stop, and where it came from. A search result, or a saved context,
 * only counts when it is about THAT stop; an older result for another stop (or no stop) must not decide, because it would keep
 * asking for a meeting point the current context already knows. With no next stop selected the old rule applies (result, else context).
 * When nothing current is known yet the status is "lookup required", which shows "Checking..." rather than a prompt.
 */
export function currentContextStatus({ result, context, boundItemId }) {
  if (boundItemId == null) {
    if (result?.contextStatus) return { status: result.contextStatus, from: 'result' };
    return { status: context?.status, from: context?.status ? 'context' : 'none' };
  }
  if (result?.contextStatus && result.nextCommitment?.itineraryItemId === boundItemId)
    return { status: result.contextStatus, from: 'result' };
  if (context?.status && context.next?.itineraryItemId === boundItemId) return { status: context.status, from: 'context' };
  return { status: 'CONTEXT_LOOKUP_REQUIRED', from: 'none' };
}
