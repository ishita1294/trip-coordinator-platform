import { apiFetch } from './authenticatedApi.js';
import { readResponse } from './travelDocumentsApi.js';

export async function readProposals(tripId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals`), 'The proposed plans could not be loaded.');
}

export async function proposePlan(tripId, proposal) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(proposal),
  }), 'The plan could not be proposed.');
}

export async function voteOnProposal(tripId, proposalId, vote) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals/${proposalId}/vote`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ vote }),
  }), 'Your vote could not be saved.');
}

export async function withdrawProposal(tripId, proposalId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals/${proposalId}/withdraw`, { method: 'POST' }),
    'The plan could not be withdrawn.');
}

export async function agreeProposal(tripId, proposalId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals/${proposalId}/agree`, { method: 'POST' }),
    'The plan could not be added.');
}

export async function declineProposal(tripId, proposalId) {
  return readResponse(await apiFetch(`/api/trips/${tripId}/proposals/${proposalId}/decline`, { method: 'POST' }),
    'The plan could not be turned down.');
}
