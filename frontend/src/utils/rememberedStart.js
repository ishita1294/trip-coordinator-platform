import { uiKey } from './uiSession.js';

const validPlaceId = id => typeof id === 'string' && /^[A-Za-z0-9_-]{1,255}$/.test(id);

export function rememberStart(actorId, tripId, place) {
  const key = uiKey(actorId, 'start-point', tripId);
  if (!key || !validPlaceId(place?.id)) return;
  try {
    window.localStorage.setItem(key, JSON.stringify({ placeId: place.id }));
  } catch {
  }
}

export function readRememberedStart(actorId, tripId) {
  const key = uiKey(actorId, 'start-point', tripId);
  if (!key) return null;
  try {
    const saved = JSON.parse(window.localStorage.getItem(key));
    return validPlaceId(saved?.placeId) ? { placeId: saved.placeId } : null;
  } catch {
    return null;
  }
}

export function forgetStart(actorId, tripId) {
  const key = uiKey(actorId, 'start-point', tripId);
  try {
    if (key) window.localStorage.removeItem(key);
  } catch {
  }
}

const lookups = new Map();

/**
 * Looks the remembered starting place up at most once per page load for each trip and traveller, and hands the same answer to every
 * window that asks (a refusal or a failure is shared too, so the server is never asked again and again). load is a function that
 * makes the one request. Gives { ok, status, place }.
 */
export function loadRememberedStartOnce(actorId, tripId, placeId, load) {
  const key = `${actorId}:${tripId}`;
  const known = lookups.get(key);
  if (known && known.placeId === placeId) return known.result;
  const result = Promise.resolve()
    .then(load)
    .then(async response => (response.ok ? { ok: true, status: response.status, place: await response.json() } : { ok: false,
      status: response.status }))
    .catch(() => ({ ok: false, status: 0 }));
  lookups.set(key, { placeId, result });
  return result;
}

export function resetRememberedStartLookups() {
  lookups.clear();
}

export function startContextOf(place, zone) {
  return { zone, name: place?.name, city: place?.city || '', country: place?.country || '' };
}
