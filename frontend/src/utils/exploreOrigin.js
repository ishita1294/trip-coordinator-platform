import { freshObservation } from './locationObservation.js';

export const validPlaceId = id => typeof id === 'string' && /^[A-Za-z0-9_-]{1,255}$/.test(id);

const sameCoordinates = (a, b) => Boolean(a && b) && Math.abs(a.latitude - b.latitude) < 1e-5 && Math.abs(a.longitude - b.longitude) < 1e-5;

/**
 * `start` is what the screen knows about the starting point: displayObservation (the usable location), selectedOriginPlaceId,
 * explicitOrigin (the place the traveller picked) and echo (the place the server last confirmed for a start sent by identity).
 */
export function originForPlanning(start, input = null) {
  const location = input ? input.location : start.displayObservation;
  if (freshObservation(location)) return { location };
  const id = input?.originPlaceId || start.selectedOriginPlaceId;
  if (validPlaceId(id)) return { originPlaceId: id };
  throw new Error('Select a starting place or refresh your current location before planning.');
}

// A search from a start chosen as a place sends the place identity every time, so the server looks the place up again and the AI is
// told its name and area on every search, not only the first. Coordinates are sent instead only when the traveller has moved the
// start away from that place (for example a pin dropped elsewhere on the map), because then the identity would be wrong.
export function originForSearch(start, input = null) {
  const id = input?.originPlaceId || start.selectedOriginPlaceId;
  if (!validPlaceId(id)) return originForPlanning(start, input);
  const location = input ? input.location : start.displayObservation;
  const unmoved = [start.explicitOrigin?.id === id ? start.explicitOrigin.coordinates : null, start.echo?.id === id ? start.echo.coordinates : null];
  const sameSpot = unmoved.some(spot => spot && sameCoordinates(spot, location?.coordinates));
  return !freshObservation(location) || sameSpot ? { originPlaceId: id } : originForPlanning(start, input);
}

export function planningContext(start, input) {
  const { location, originPlaceId, ...context } = input;
  return { ...context, ...originForPlanning(start, input) };
}
