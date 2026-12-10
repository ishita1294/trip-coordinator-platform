import { useState } from 'react';
import * as api from '../api/assistantApi.js';
import { sendFeedback } from '../api/recommendationsApi.js';
import { suggestedVisitMinutes } from './ExploreActivityPlan.jsx';
import { localInstant } from '../utils/exploreTime.js';
import { roundUpToFive } from '../utils/visitTimes.js';
import { routeMinutes } from '../utils/planPreview.js';

export const WINDOW_GONE = 'Your free time has changed. Ask again to get places for the new time.';

export const STALE_NOTICE = 'Your start point was out of date, so the plan was checked again. Review it and add when ready.';

export function readContext(tripId, windowId, startAt, startPlaceId = null) {
  return api.readPlanContext(tripId, windowId, startAt, startPlaceId).catch(error => {
    throw error.status === 400 ? new Error(WINDOW_GONE) : error;
  });
}

export const submissionFor = (result, plan) => ({
  requestId: crypto.randomUUID(), explicitlyApproved: true, previewToken: result.token, plan,
});

// A plan that does not fit still comes back with each stop's problems, so it can be shown and fixed.
export async function previewChecked(tripId, plan, failure) {
  const result = await api.previewPlan(tripId, plan);
  if (!['READY', 'REVIEW_REQUIRED'].includes(result.status) || result.visits?.length !== plan.stops.length)
    throw new Error(result.reasons?.join(' ') || failure);
  return result;
}

// Previews the plan again after the traveller changes one stop's start or length. The planner needs every start or none:
// stops before the edited one keep their previewed starts, and each one after it starts when you could arrive from the stop before.
export async function previewEdit(tripId, plan, preview, placeId, change, zone) {
  const edited = plan.stops.findIndex(stop => stop.placeId === placeId);
  const stops = [];
  plan.stops.forEach((stop, i) => {
    const visit = preview.visits.find(found => found.placeId === stop.placeId);
    const previewed = new Date(roundUpToFive(Date.parse(visit.startsAt))).toISOString();
    if (i < edited) return stops.push({ ...stop, visitAt: previewed });
    if (i > edited) {
      const before = stops[i - 1];
      const arrives = Date.parse(before.visitAt) + (before.visitMinutes + (routeMinutes(visit.inbound) ?? 0)) * 60000;
      return stops.push({ ...stop, visitAt: new Date(roundUpToFive(arrives)).toISOString() });
    }
    const next = { ...stop, visitAt: change.start ? localInstant(change.start, zone) : previewed };
    if (Date.parse(next.visitAt) % 300000 !== 0) throw new Error('Visit times must be on a 5-minute mark, such as 11:05.');
    stops.push(change.minutes ? { ...next, visitMinutes: change.minutes } : next);
  });
  const next = { ...plan, stops };
  return { plan: next, result: await previewChecked(tripId, next, 'These places could not be planned.') };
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

export function DestinationChoice({ destination, busy, action = 'Check plan', onCheck }) {
  const { destinations, destinationId, setDestinationId } = destination;
  return <p>
    <label>Destination <select value={destinationId} onChange={event => setDestinationId(event.target.value)}>
      <option value="">Choose…</option>
      {destinations.map(found => <option key={found.id} value={found.id}>{found.name}</option>)}
    </select></label>
    <button type="button" disabled={!destinationId || !!busy} onClick={() => onCheck(destinationId)}>{action}</button>
  </p>;
}
