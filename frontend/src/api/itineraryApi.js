import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';
import { formatDay } from '../utils/dateFormat.js';

const KNOWN_REASONS = {
  END_BEFORE_START: () => 'The end time has to be after the start time.',
  OUTSIDE_TRIP_DATES: ({ trip }) =>
    `That day is outside your trip${tripDates(trip)}. Pick a day inside the trip, or extend the trip first.`,
  ALREADY_EXISTS: () => 'You already have an item with the same name and time.',
  DOCUMENT_LINKED: () => 'This item comes from a booking document, so it can’t be changed here. '
    + 'Correct the booking in Travel Documents instead.',
  PARTICIPANT_NEEDED: () => 'Choose who this item is for.',
  ITINERARY_NOT_FOUND: () => 'This trip has no itinerary yet.',
  ITEM_NOT_FOUND: () => 'That item no longer exists. Refresh the page to see the current plan.',
};

const tripDates = trip => (trip ? ` (${formatDay(trip.startDate)} – ${formatDay(trip.endDate)})` : '');

export function explainItemError(error, context = {}) {
  const say = Object.hasOwn(KNOWN_REASONS, error?.code) ? KNOWN_REASONS[error.code] : null;
  if (say) return say(context);
  if (error?.status === 403) return 'You don’t have permission to change this itinerary.';
  if (error?.status === 404) return 'That item or trip could not be found. Refresh the page and try again.';
  const message = String(error?.message || '').trim();
  return message || 'Something went wrong while saving. Please try again.';
}

const json = { 'Content-Type': 'application/json' };

/**
 * The body the server expects for an item: title, local start and end, how flexible it is, and the time zone only when one
 * was given (the server keeps the saved zone when none is sent, and never picks one itself).
 */
function itemBody({ title, startDateTime, endDateTime, flexibility, timeZone }) {
  const body = { title: title.trim(), startDateTime, endDateTime: endDateTime || null, flexibility };
  if (timeZone && timeZone.trim()) body.timeZone = timeZone.trim();
  return body;
}

export async function createItem(tripId, values) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items`, { method: 'POST', headers: json, body: JSON.stringify(itemBody(values)) }),
    'Unable to add this item.');
}

export async function addPerson(tripId, itemId, memberId) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}/participants/${memberId}`, { method: 'POST' }),
    'Unable to add this person.');
}

export async function leavePlan(tripId, itemId) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}/participants/me`, { method: 'DELETE' }),
    'Unable to leave this plan.');
}

export async function updateItem(tripId, itemId, values) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}`,
    { method: 'PUT', headers: json, body: JSON.stringify(itemBody(values)) }), 'Unable to save this item.');
}

export async function saveItemNote(tripId, itemId, note) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}/note`,
    { method: 'PUT', headers: json, body: JSON.stringify({ note }) }), 'Unable to save the note.');
}

export async function deleteItem(tripId, itemId) {
  const response = await apiFetch(`/api/trips/${tripId}/itinerary/items/${itemId}`, { method: 'DELETE' });
  if (!response.ok) await readResponse(response, 'Unable to remove this item.');
}

export async function loadFreeTime(tripId, userId) {
  const response = await apiFetch(`/api/trips/${tripId}/explore/opportunities?userId=${encodeURIComponent(userId)}`);
  if (!response.ok) return { windows: [], hours: null };
  const schedule = await response.json();
  return { windows: Array.isArray(schedule?.opportunities) ? schedule.opportunities : [], hours: schedule?.hours || null };
}

export async function loadFreeTogether(tripId) {
  const response = await apiFetch(`/api/trips/${tripId}/free-together`);
  if (!response.ok) return [];
  const days = await response.json();
  return Array.isArray(days) ? days : [];
}

/** The current Google names of the Explore stops (item ID to name); a failed lookup just means no names are shown. */
export async function loadPlaceNames(tripId) {
  const none = { names: {}, attribution: '' };
  try {
    const response = await apiFetch(`/api/trips/${tripId}/itinerary/place-names`);
    if (!response.ok) return none;
    const found = await response.json();
    return { names: found?.names || {}, attribution: found?.attribution || '' };
  } catch {
    return none;
  }
}

export async function saveItemZone(tripId, itemId, timeZone) {
  const items = await readResponse(await apiFetch(`/api/trips/${tripId}/itinerary/items`), 'Unable to read the itinerary.');
  const item = (Array.isArray(items) ? items : []).find(candidate => candidate.id === itemId);
  if (!item) throw new Error('Itinerary item not found');
  return updateItem(tripId, itemId, {
    title: item.title, startDateTime: item.startDateTime, endDateTime: item.endDateTime, flexibility: item.flexibility, timeZone,
  });
}

export function destinationZone(destinations) {
  const zones = [...new Set((Array.isArray(destinations) ? destinations : []).map(place => place.timezone).filter(Boolean))];
  return zones.length === 1 ? zones[0] : '';
}

export async function loadSuggestedZone(tripId) {
  try {
    const zone = destinationZone(await readResponse(await apiFetch(`/api/trips/${tripId}/destinations`), 'No destinations.'));
    if (zone) return zone;
  } catch { /* fall through to the Exploration hours */ }
  try {
    const saved = await readResponse(await apiFetch(`/api/trips/${tripId}/explore/hours`), 'No hours.');
    return saved?.hours?.timeZone || '';
  } catch {
    return '';
  }
}
