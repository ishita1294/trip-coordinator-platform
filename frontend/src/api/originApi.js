import { apiFetch } from './authenticatedApi.js';
import { selectedObservation } from '../utils/locationObservation.js';
import { problemMessage } from '../utils/problemMessage.js';

const JSON_HEADERS = { 'Content-Type': 'application/json' };

export async function readReservation(tripId, itemId, { signal, failure }) {
  const response = await apiFetch(`/api/trips/${tripId}/itinerary/items`, { signal });
  if (!response.ok) throw new Error(failure);
  const items = await response.json();
  return items.find(item => item.id === itemId)?.reservation;
}

export async function lookupVenueOrigins(tripId, userId, originItemId, query, signal) {
  const params = `userId=${encodeURIComponent(userId)}&originItemId=${originItemId}&query=${encodeURIComponent(query)}`;
  const lookup = await apiFetch(`/api/trips/${tripId}/explore/origins?${params}`, { signal });
  const data = await lookup.json();
  if (!lookup.ok) throw new Error(problemMessage(data, 'Unable to resolve the preceding venue.'));
  return data;
}

/** The places in a venue lookup that can be offered: named, with usable coordinates. */
export function venueChoices(data) {
  return (Array.isArray(data) ? data : data.destinationChoices || [])
    .filter(
      place =>
        place?.id &&
        place.name &&
        Number.isFinite(place.coordinates?.latitude) &&
        Number.isFinite(place.coordinates?.longitude) &&
        Math.abs(place.coordinates.latitude) <= 90 &&
        Math.abs(place.coordinates.longitude) <= 180
    )
    .map(place => ({ ...place, observedAt: selectedObservation().observedAt }));
}

export async function verifySavedEndpoint(tripId, evidence, signal) {
  const response = await apiFetch(
    `/api/trips/${tripId}/reservations/${evidence.reservationId}/ending-location?version=${evidence.version}`,
    { signal }
  );
  const data = await response.json();
  if (!response.ok) throw new Error(problemMessage(data, 'Unable to verify the confirmed endpoint.'));
  return data;
}

export async function saveEndingLocation(tripId, reservationId, review, signal) {
  const response = await apiFetch(`/api/trips/${tripId}/reservations/${reservationId}/ending-location`, {
    method: 'PUT',
    headers: JSON_HEADERS,
    signal,
    body: JSON.stringify(review),
  });
  let saved;
  try {
    saved = await response.json();
  } catch {
    throw new Error(`Unable to read the ending-location response (HTTP ${response.status}). Refresh the booking before retrying.`);
  }
  if (!response.ok) {
    const failure =
      response.status === 409
        ? 'The ending location was not changed. Refresh the booking and try again; another update may have changed its version.'
        : `Unable to save the activity endpoint (HTTP ${response.status}).`;
    throw new Error(problemMessage(saved, failure));
  }
  return saved;
}

export async function refreshOpportunities(tripId, body, signal) {
  const refresh = await apiFetch(`/api/trips/${tripId}/explore/opportunities`, {
    method: 'POST',
    headers: JSON_HEADERS,
    signal,
    body: JSON.stringify(body),
  });
  const fresh = await refresh.json();
  if (!refresh.ok) throw new Error(problemMessage(fresh, 'Endpoint saved; refresh the available windows.'));
  return fresh;
}
