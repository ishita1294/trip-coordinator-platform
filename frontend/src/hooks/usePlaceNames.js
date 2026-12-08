import { createContext, useContext, useEffect, useRef, useState } from 'react';
import { loadPlaceNames } from '../api/itineraryApi.js';

const none = { names: {}, attribution: '', loading: false, refresh() {} };
export const PlaceNamesContext = createContext(none);
export const usePlaceNames = () => useContext(PlaceNamesContext);

/** Looks the names up once per trip, kept in memory only; `reloadKey` changes when the itinerary changes elsewhere. */
export function usePlaceNamesStore(tripId, reloadKey) {
  const [found, setFound] = useState({ names: {}, attribution: '' });
  const [loading, setLoading] = useState(true);
  const latest = useRef(0);
  const askedFor = useRef('');

  async function refresh() {
    const requestNumber = ++latest.current;
    setLoading(true);
    const loaded = await loadPlaceNames(tripId);
    if (requestNumber !== latest.current) return;
    setFound(loaded);
    setLoading(false);
  }

  useEffect(() => {
    // React may run this effect again with the same inputs (strict mode, hot reload); each ask costs Google calls.
    if (tripId == null) return;
    const key = `${tripId}:${reloadKey}`;
    if (askedFor.current === key) return;
    askedFor.current = key;
    refresh();
  }, [tripId, reloadKey]);
  return { ...found, loading, refresh };
}
