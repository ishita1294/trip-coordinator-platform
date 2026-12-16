import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';

export async function readMembers(tripId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/members`), 'The members could not be loaded.');
}

export async function removeMember(tripId, userId) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/members/${userId}`, { method: 'DELETE' }),
    'The member could not be removed.');
}

export async function leaveTrip(tripId) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/members/me`, { method: 'DELETE' }),
    'You could not leave the trip.');
}

export async function readInvites(tripId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/invites`), 'The invites could not be loaded.');
}

export async function sendInvite(tripId, email) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/invites`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email }),
  }), 'The invite could not be sent.');
}

export async function cancelInvite(tripId, inviteId) {
  await readResponse(await apiFetch(`/api/trips/${tripId}/invites/${inviteId}`, { method: 'DELETE' }),
    'The invite could not be cancelled.');
}

export async function readMyInvites() {
  return readResponse(await apiFetch('/api/me/invites'), 'Your invites could not be loaded.');
}

export async function acceptInvite(inviteId) {
  return readResponse(await apiFetch(`/api/me/invites/${inviteId}/accept`, { method: 'POST' }),
    'The invite could not be accepted.');
}

export async function declineInvite(inviteId) {
  return readResponse(await apiFetch(`/api/me/invites/${inviteId}/decline`, { method: 'POST' }),
    'The invite could not be declined.');
}

export async function saveMyName(name) {
  return readResponse(await apiFetch('/api/me', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name }),
  }), 'Your name could not be saved.');
}

export async function completeSetup() {
  const response = await apiFetch('/api/me/setup/complete', { method: 'POST' });
  if (!response.ok) throw new Error('Unable to finish the setup. Please try again.');
}
