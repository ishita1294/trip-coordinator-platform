import { apiFetch } from './authenticatedApi.js';

async function readJson(url, failure) {
  const response = await apiFetch(url);
  if (!response.ok) throw new Error(failure);
  return response.json();
}

export async function readNotifications() {
  return (await readJson('/api/me/notifications', 'Notifications could not be loaded.')).items;
}

export async function readUnreadCount() {
  return (await readJson('/api/me/notifications/unread-count', 'Notifications could not be counted.')).count;
}

export async function markRead(id) {
  const response = await apiFetch(`/api/me/notifications/${encodeURIComponent(id)}/read`, { method: 'POST' });
  if (!response.ok) throw new Error('The notification could not be marked as read.');
}
