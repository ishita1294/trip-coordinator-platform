import { apiFetch } from './authenticatedApi.js';

const JSON_HEADERS = { 'Content-Type': 'application/json' };

export function pushSupported() {
  return 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window;
}

export function registerPushWorker() {
  if (!pushSupported()) return;
  // Push is best-effort; the app works without the worker.
  navigator.serviceWorker.register('/push-worker.js').catch(() => {});
}

// The server answers 404 while push is not set up, which hides the button.
export async function readPublicKey() {
  const response = await apiFetch('/api/me/push/public-key');
  if (!response.ok) return null;
  return (await response.json()).publicKey;
}

async function currentSubscription() {
  const registration = await navigator.serviceWorker.ready;
  return registration.pushManager.getSubscription();
}

export async function isSubscribed() {
  return Boolean(await currentSubscription());
}

function keyBytes(publicKey) {
  const padded = publicKey.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(publicKey.length / 4) * 4, '=');
  return Uint8Array.from(atob(padded), character => character.charCodeAt(0));
}

// Returns false when the person does not allow notifications in the browser.
export async function subscribe() {
  if (await Notification.requestPermission() !== 'granted') return false;
  const publicKey = await readPublicKey();
  if (!publicKey) throw new Error('Notifications are not set up.');
  const registration = await navigator.serviceWorker.ready;
  const subscription = await registration.pushManager.subscribe({
    userVisibleOnly: true,
    applicationServerKey: keyBytes(publicKey),
  });
  const { endpoint, keys } = subscription.toJSON();
  const response = await apiFetch('/api/me/push-subscriptions', {
    method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ endpoint, keys: { p256dh: keys.p256dh, auth: keys.auth } }),
  });
  if (!response.ok) {
    await subscription.unsubscribe();
    throw new Error('Notifications could not be turned on.');
  }
  return true;
}

export async function unsubscribe() {
  const subscription = await currentSubscription();
  if (!subscription) return;
  const response = await apiFetch('/api/me/push-subscriptions/remove', {
    method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ endpoint: subscription.endpoint }),
  });
  if (!response.ok) throw new Error('Notifications could not be turned off.');
  await subscription.unsubscribe();
}
