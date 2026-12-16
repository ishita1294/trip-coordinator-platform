import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';

const json = { 'Content-Type': 'application/json' };

export const INTEREST_CHOICES = ['culture', 'history', 'food', 'markets', 'nature', 'outdoors', 'art', 'nightlife', 'shopping',
  'relaxation'];
export const TRAVEL_MODE_CHOICES = ['walking', 'transit', 'taxi', 'car'];
export const BUDGET_CHOICES = [['budget', 'On a budget'], ['sensible', 'Sensibly priced'], ['upscale', 'Upscale'], ['luxury', 'Luxury']];
const OLD_BUDGET_WORDS = { low: 'sensible', medium: 'upscale', high: 'luxury' };
export const budgetWord = value => OLD_BUDGET_WORDS[value] || value;
export const COMPANION_CHOICES = ['solo', 'partner', 'kids', 'parents', 'friends'];
export const NOT_FOR_ME_REASONS = [
  ['', 'No reason'], ['not_interested', 'Not interested'], ['too_far', 'Too far'],
  ['too_expensive', 'Too expensive'], ['already_been', 'Already been'],
];

export const words = text => text.split(',').map(word => word.trim()).filter(Boolean);

export const emptyToNull = value => (value === '' || (Array.isArray(value) && !value.length) ? null : value);

const preferencesUrl = tripId => (tripId ? `/api/trips/${tripId}/me/preferences` : '/api/me/preferences');

export async function loadPreferences(tripId = null) {
  return readResponse(await apiFetch(preferencesUrl(tripId)), 'Unable to load your preferences.');
}

export async function loadEffectivePreferences(tripId) {
  return readResponse(await apiFetch(`${preferencesUrl(tripId)}/effective`), 'Unable to load your preferences.');
}

export async function savePreferences(values, tripId = null) {
  return readResponse(await apiFetch(preferencesUrl(tripId), { method: 'PUT', headers: json, body: JSON.stringify(values) }),
    'Unable to save your preferences.');
}

export async function interpretSetupText(text) {
  return readResponse(await apiFetch('/api/me/setup/interpret', { method: 'POST', headers: json, body: JSON.stringify({ text }) }),
    "Couldn't read that. Try again, or skip this step.");
}

/** Removes this trip's changes so the trip goes back to the person's own preferences. */
export async function clearTripPreferences(tripId) {
  const response = await apiFetch(preferencesUrl(tripId), { method: 'DELETE' });
  if (!response.ok) throw new Error('Unable to clear this trip’s preferences.');
}

export async function sendFeedback(tripId, { placeId, action, reason }) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/recommendation-feedback`,
    { method: 'POST', headers: json, body: JSON.stringify({ placeId, action, reason: reason || null }) }),
  'Unable to save that. Please try again.');
}

export async function loadHiddenPlaces(tripId) {
  const data = await readResponse(await apiFetch(`/api/trips/${tripId}/recommendation-feedback/hidden/names`),
    'Unable to load the hidden places.');
  return data.places || [];
}

export async function restoreHiddenPlace(tripId, placeId) {
  const response = await apiFetch(`/api/trips/${tripId}/recommendation-feedback/dismissals/${encodeURIComponent(placeId)}`,
    { method: 'DELETE' });
  if (!response.ok) throw new Error('Unable to bring that place back.');
}

export async function saveTripNotes(trip, notes) {
  return readResponse(await apiFetch(`/api/trips/${trip.id}`, { method: 'PUT', headers: json,
    body: JSON.stringify({ name: trip.name, startDate: trip.startDate, endDate: trip.endDate, tripType: trip.tripType,
      tripNotes: notes }) }),
  'Unable to save the trip notes.');
}
