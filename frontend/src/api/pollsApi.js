import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';

export async function readPolls(tripId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls`), 'The polls could not be loaded.');
}

// One poll with the names of all its places; the list only names a closed poll's winner.
export async function readPoll(tripId, pollId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls/${pollId}`), 'The poll could not be loaded.');
}

export async function createPoll(tripId, poll) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(poll),
  }), 'The poll could not be sent.');
}

// The choice is { optionId } or { none: true }.
export async function voteInPoll(tripId, pollId, choice) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls/${pollId}/vote`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(choice),
  }), 'Your vote could not be saved.');
}

export async function closePoll(tripId, pollId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls/${pollId}/close`, { method: 'POST' }),
    'The poll could not be closed.');
}

export async function pickPollWinner(tripId, pollId, optionId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls/${pollId}/pick`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ optionId }),
  }), 'Your pick could not be saved.');
}

export async function joinPoll(tripId, pollId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/polls/${pollId}/join`, { method: 'POST' }),
    'You couldn’t be added to the plan.');
}
