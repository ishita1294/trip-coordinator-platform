import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';
import { formatDay } from '../utils/dateFormat.js';

/** What the server says when an item is refused, mapped to what a traveller should read. */
const KNOWN_REASONS = [
  [/end time cannot be before start/i, () => 'The end time has to be after the start time.'],
  [/within trip dates/i, ({ trip }) => `That day is outside your trip${tripDates(trip)}. Pick a day inside the trip, or extend the trip first.`],
  [/already exists/i, () => 'You already have an item with the same name and time.'],
  [/document-linked/i, () => 'This item comes from a booking document, so it can’t be changed here. '
    + 'Correct the booking in Travel Documents instead.'],
  [/participant is required/i, () => 'Choose who this item is for.'],
  [/itinerary not found/i, () => 'This trip has no itinerary yet.'],
  [/item not found/i, () => 'That item no longer exists. Refresh the page to see the current plan.'],
];

/** The trip dates in brackets, like " (Tue 10 Nov – Thu 12 Nov)", or nothing when the trip is not known. */
const tripDates = trip => (trip ? ` (${formatDay(trip.startDate)} – ${formatDay(trip.endDate)})` : '');

/**
 * Turns a failed itinerary request into one plain sentence. Known server reasons get a friendly wording;
 * permission and lookup failures say what they mean; anything else gets a general "try again" message.
 */
export function explainItemError(error, context = {}) {
  const text = String(error?.message || '');
  for (const [pattern, say] of KNOWN_REASONS) if (pattern.test(text)) return say(context);
  if (error?.status === 403) return 'You don’t have permission to change this itinerary.';
  if (error?.status === 404) return 'That item or trip could not be found. Refresh the page and try again.';
  return 'Something went wrong while saving. Please try again.';
}

const json = { 'Content-Type': 'application/json' };

/** The body the server expects for an item: title, local start and end, and how flexible it is. */
function itemBody({ title, startDateTime, endDateTime, flexibility }) {
  return { title: title.trim(), startDateTime, endDateTime: endDateTime || null, flexibility };
}

/** Adds a hand-made item to the trip's itinerary. Group trips must say who it is for (the signed-in member). */
export async function createItem(tripId, values, memberId = null) {
  const body = { ...itemBody(values), ...(values.forMembers ? { participantIds: [memberId] } : {}) };
  return readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items`, { method: 'POST', headers: json, body: JSON.stringify(body) }),
    'Unable to add this item.');
}

/** Changes the title and times of a hand-made item. */
export async function updateItem(tripId, itemId, values) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}`,
    { method: 'PUT', headers: json, body: JSON.stringify(itemBody(values)) }), 'Unable to save this item.');
}

/** Removes an item from the itinerary. */
export async function deleteItem(tripId, itemId) {
  const response = await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}`, { method: 'DELETE' });
  if (!response.ok) await readResponse(response, 'Unable to remove this item.');
}

/** The traveller's free-time windows for the whole trip (an empty list if the server cannot work them out). */
export async function loadFreeWindows(tripId, userId) {
  const response = await apiFetch(`/api/trips/${tripId}/explore/opportunities?userId=${encodeURIComponent(userId)}`);
  if (!response.ok) return [];
  const schedule = await response.json();
  return Array.isArray(schedule?.opportunities) ? schedule.opportunities : [];
}
