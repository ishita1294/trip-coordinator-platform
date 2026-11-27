import { useRef, useState } from 'react';
import { loadHiddenPlaces, restoreHiddenPlace } from '../api/recommendationsApi.js';

/**
 * The "Hidden" list: places the traveller marked "Not for me" on this trip, with a button to bring each back.
 * A place brought back that is not on the current results says it will be included on the next search.
 * It only asks the server when opened, because the names are looked up from Google each time (only place IDs are saved).
 */
export default function HiddenPlacesPanel({ tripId, refreshKey = 0, onRestored }) {
  const [places, setPlaces] = useState(null);
  const [error, setError] = useState('');
  const [note, setNote] = useState('');
  const asked = useRef(false);

  async function open(event) {
    if (!event.currentTarget.open || asked.current) return;
    asked.current = true;
    setError('');
    try {
      setPlaces(await loadHiddenPlaces(tripId));
    } catch (failure) {
      asked.current = false;
      setError(failure.message);
    }
  }

  async function restore(placeId) {
    setError('');
    setNote('');
    try {
      await restoreHiddenPlace(tripId, placeId);
      setPlaces(previous => previous.filter(place => place.placeId !== placeId));
      if (onRestored?.(placeId) === false) setNote('It will be included the next time you search.');
    } catch (failure) {
      setError(failure.message);
    }
  }

  return <details className="explore-card hidden-places" key={refreshKey} onToggle={open}><summary>Hidden places</summary>
    {error && <p role="alert">{error}</p>}
    {note && <p role="status">{note}</p>}
    {places && !places.length && <p>You have not hidden any places on this trip.</p>}
    {places?.length > 0 && <ul>{places.map(place => <li key={place.placeId}>{place.name || 'A place you hid'}{' '}
      <button type="button" onClick={() => restore(place.placeId)}>Bring back</button></li>)}</ul>}
    {places?.some(place => place.name) && <p className="explore-attribution">Place names from Google Maps</p>}
  </details>;
}
