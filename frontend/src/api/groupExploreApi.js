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

// A booking can have its position saved; a place added from Explore only has its Google place ID.
const savedPosition = item => item.reservation?.structuredLocation?.latitude != null ? item.reservation.structuredLocation : null;
const savedPlaceId = item => item.activity?.googlePlaceId || item.reservation?.meetingPlaceId;

// The position of the located plan closest to that day. Flights are skipped, as they start away from where the group will be,
// and so are cancelled bookings.
async function nearestPlanPosition(tripId, userId, date) {
  const response = await apiFetch(`/api/trips/${tripId}/itinerary/items`);
  if (!response.ok) return null;
  const daysAway = item => Math.abs(Date.parse(item.startDateTime.slice(0, 10)) - Date.parse(date));
  const nearest = (await response.json())
    .filter(item => item.reservation?.type !== 'FLIGHT' && item.reservation?.status !== 'CANCELLED')
    .filter(item => savedPosition(item) || savedPlaceId(item))
    .sort((first, second) => daysAway(first) - daysAway(second))[0];
  if (!nearest) return null;
  if (savedPosition(nearest)) return savedPosition(nearest);
  const params = new URLSearchParams({ userId, placeId: savedPlaceId(nearest) });
  const place = await apiFetch(`/api/trips/${tripId}/explore/origin-place?${params}`);
  return place.ok ? (await place.json()).coordinates : null;
}

export async function meetingSearchBias(tripId, userId, date) {
  const fromPlans = await nearestPlanPosition(tripId, userId, date);
  if (fromPlans) return fromPlans;
  const response = await apiFetch(`/api/trips/${tripId}/explore/context?userId=${userId}`);
  if (!response.ok) return null;
  return (await response.json()).next?.destination || null;
}

export async function findMeetingPlaces(tripId, userId, query, bias) {
  const params = new URLSearchParams({ userId, query });
  if (bias) {
    params.set('biasLatitude', bias.latitude);
    params.set('biasLongitude', bias.longitude);
  }
  const found = await readResponse(await apiFetch(`/api/trips/${tripId}/explore/origins?${params}`), 'Unable to find places.');
  return venueChoices(found);
}
