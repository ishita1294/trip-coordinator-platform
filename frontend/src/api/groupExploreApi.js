import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';
import { venueChoices } from './originApi.js';

export async function findPlacesForEveryone(tripId, search) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/explore/group`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(search),
  }), 'The search couldn’t be run. Try again.');
}

export async function findMeetingPlaces(tripId, userId, query) {
  const params = new URLSearchParams({ userId, query });
  const found = await readResponse(await apiFetch(`/api/trips/${tripId}/explore/origins?${params}`), 'Unable to find places.');
  return venueChoices(found);
}
