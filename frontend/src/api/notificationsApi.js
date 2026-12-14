import { apiFetch } from './authenticatedApi.js';

async function readJson(url, failure) {
  const response = await apiFetch(url);
  if (!response.ok) throw new Error(failure);
  return response.json();
}

export async function readNotifications(tab = 'all') {
  const query = tab === 'all' ? '' : `?tab=${tab}`;
  return (await readJson(`/api/me/notifications${query}`, 'Notifications could not be loaded.')).items;
}

export async function readActions() {
  return readJson('/api/me/actions', 'Your actions could not be loaded.');
}

export async function readSummary() {
  const response = await apiFetch('/api/me/notifications/summary', { method: 'POST' });
  if (!response.ok) throw new Error('The summary could not be loaded.');
  return (await response.json()).summary;
}

export async function markAllRead(tab) {
  const response = await apiFetch(`/api/me/notifications/read-all?tab=${tab}`, { method: 'POST' });
  if (!response.ok) throw new Error('The notifications could not be marked as read.');
}

export async function readUnreadCount() {
  return (await readJson('/api/me/notifications/unread-count', 'Notifications could not be counted.')).count;
}

export async function markRead(id) {
  const response = await apiFetch(`/api/me/notifications/${encodeURIComponent(id)}/read`, { method: 'POST' });
  if (!response.ok) throw new Error('The notification could not be marked as read.');
}
