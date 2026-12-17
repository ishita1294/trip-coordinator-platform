import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';

const base = () => '/api/ai/conversations';
const conversation = id => `${base()}/${encodeURIComponent(id)}`;

// A timeout does not mean the server stopped. Callers retain the request ID for recovery.
async function request(url, signal, options = {}) {
  const controller = new AbortController();
  const cancel = () => controller.abort();
  if (signal?.aborted) cancel();
  signal?.addEventListener('abort', cancel, { once: true });
  const timer = setTimeout(cancel, options.method === 'POST' ? 270_000 : 30_000);
  try {
    return await readResponse(await apiFetch(url, { ...options, signal: controller.signal }), 'Unable to reach Ask AI.');
  } finally {
    clearTimeout(timer);
    signal?.removeEventListener('abort', cancel);
  }
}

export const createConversation = (tripId, initialBookingId, signal) => request(base(), signal, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ ...(tripId == null ? {} : { initialTripId: tripId }),
    ...(initialBookingId == null ? {} : { initialReservationId: initialBookingId }) }),
});
export const readConversation = (id, afterSequence, signal) => request(
  `${conversation(id)}?afterSequence=${afterSequence}&pageSize=50`, signal);
export const submitMessage =
  (id, requestId, content, signal, { selectedTripId = null, timeZone = null, everyone = false } = {}) => request(`${conversation(id)}/messages`, signal, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ requestId, content,
    ...(selectedTripId == null ? {} : { selectedTripId }), ...(timeZone == null ? {} : { timeZone }), everyone }),
});
export const readMessagePlaces = (id, sequence, signal) => request(
  `${conversation(id)}/messages/${encodeURIComponent(sequence)}/places`, signal);
export const confirmChange = (id, changeId, signal) => request(
  `${conversation(id)}/changes/${encodeURIComponent(changeId)}/confirm`, signal, { method: 'POST' });
export const skipChange = (id, changeId, signal) => request(
  `${conversation(id)}/changes/${encodeURIComponent(changeId)}/skip`, signal, { method: 'POST' });
export const readTurn = (id, requestId, signal) => request(
  `${conversation(id)}/turns/${encodeURIComponent(requestId)}`, signal);

export const readPlace = (tripId, userId, placeId, signal) => request(
  `/api/trips/${encodeURIComponent(tripId)}/explore/origin-place?userId=${encodeURIComponent(userId)}`
    + `&placeId=${encodeURIComponent(placeId)}`, signal);

const trip = id => `/api/trips/${encodeURIComponent(id)}`;
const post = body => ({ method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });

export const readDestinations = (tripId, signal) => request(`${trip(tripId)}/destinations`, signal);
export const readItems = (tripId, signal) => request(`${trip(tripId)}/itinerary/items`, signal);
export const readPlanContext = (tripId, windowId, startAt, startPlaceId, signal) => request(
  `${trip(tripId)}/explore/assistant-plan-context?windowId=${encodeURIComponent(windowId)}`
    + (startAt ? `&startAt=${encodeURIComponent(startAt)}` : '')
    + (startPlaceId ? `&startPlaceId=${encodeURIComponent(startPlaceId)}` : ''), signal, { method: 'POST' });
export const previewPlan = (tripId, plan, signal) => request(`${trip(tripId)}/explore/plan/preview`, signal, post(plan));
export const applyPlan = (tripId, submission, signal) => request(`${trip(tripId)}/explore/plan/apply`, signal, post(submission));

export const readStage = (id, requestId, signal) => request(
  `${conversation(id)}/turns/${encodeURIComponent(requestId)}/stage`, signal);
