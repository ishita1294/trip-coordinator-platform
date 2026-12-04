import { useState } from 'react';
import * as api from '../api/assistantApi.js';
import { sendFeedback } from '../api/recommendationsApi.js';
import { suggestedVisitMinutes } from './ExploreActivityPlan.jsx';

export const WINDOW_GONE = 'Your free time has changed. Ask again to get places for the new time.';

export const STALE_NOTICE = 'Your start point was out of date, so the plan was checked again. Review it and add when ready.';

export function readContext(tripId, windowId) {
  return api.readPlanContext(tripId, windowId).catch(error => {
    throw error.status === 400 ? new Error(WINDOW_GONE) : error;
  });
}

// Saves the previewed plan in one go. Gives false when the preview was stale, so the caller checks the plan again.
export async function addPlan(tripId, submission, placeIds, onAdded) {
  try {
    const saved = await api.applyPlan(tripId, submission);
    if (saved.requestId !== submission.requestId || saved.itineraryItemIds?.length !== placeIds.length)
      throw new Error('The save response was incomplete.');
  } catch (error) {
    if (error.code === 'PREVIEW_STALE') return false;
    throw error;
  }
  onAdded?.();
  // Best effort: a failed feedback note must not undo the add.
  placeIds.forEach(placeId => sendFeedback(tripId, { placeId, action: 'added' }).catch(() => {}));
  return true;
}

// A live card has its visit times; a reopened one has the length saved with the answer; otherwise the usual length.
export function visitMinutesFor(place, context) {
  const live = place.visitStartsAt && Math.round((Date.parse(place.visitEndsAt) - Date.parse(place.visitStartsAt)) / 60000);
  return live || place.visitMinutes || suggestedVisitMinutes(null, context.minimumVisitMinutes);
}

export function useDestination(tripId) {
  const [destinations, setDestinations] = useState([]);
  const [destinationId, setDestinationId] = useState('');
  const [choosing, setChoosing] = useState(false);

  // Gives the destination ID to use now, or null when the traveller has to choose one first.
  async function pick() {
    const found = await api.readDestinations(tripId);
    if (found.length === 0) throw new Error('Add a destination to this trip first.');
    setDestinations(found);
    if (found.length > 1) {
      setChoosing(true);
      return null;
    }
    setDestinationId(String(found[0].id));
    return found[0].id;
  }

  return { destinations, destinationId, setDestinationId, choosing, pick };
}

export function DestinationChoice({ destination, busy, onCheck }) {
  const { destinations, destinationId, setDestinationId } = destination;
  return <p>
    <label>Destination <select value={destinationId} onChange={event => setDestinationId(event.target.value)}>
      <option value="">Choose…</option>
      {destinations.map(found => <option key={found.id} value={found.id}>{found.name}</option>)}
    </select></label>
    <button type="button" disabled={!destinationId || !!busy} onClick={() => onCheck(destinationId)}>Check plan</button>
  </p>;
}
