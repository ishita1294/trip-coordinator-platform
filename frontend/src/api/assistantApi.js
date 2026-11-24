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
  (id, requestId, content, signal, selectedTripId = null, timeZone = null) => request(`${conversation(id)}/messages`, signal, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ requestId, content,
    ...(selectedTripId == null ? {} : { selectedTripId }), ...(timeZone == null ? {} : { timeZone }) }),
});
export const readTurn = (id, requestId, signal) => request(
  `${conversation(id)}/turns/${encodeURIComponent(requestId)}`, signal);

export const readPlace = (tripId, userId, placeId, signal) => request(
  `/api/trips/${encodeURIComponent(tripId)}/explore/origin-place?userId=${encodeURIComponent(userId)}`
    + `&placeId=${encodeURIComponent(placeId)}`, signal);

export const readStage = (id, requestId, signal) => request(
  `${conversation(id)}/turns/${encodeURIComponent(requestId)}/stage`, signal);
