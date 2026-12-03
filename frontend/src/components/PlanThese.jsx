import { useEffect, useState } from 'react';
import * as api from '../api/assistantApi.js';
import PlanPreview from './PlanPreview.jsx';
import { DestinationChoice, readContext, useDestination, visitMinutesFor } from './PlanSetup.jsx';

const MOST_PICKS = 5;

// The cards the traveller ticked, in tick order.
export function usePicks() {
  const [picked, setPicked] = useState([]);
  const toggle = placeId => setPicked(previous => {
    if (previous.includes(placeId)) return previous.filter(id => id !== placeId);
    return previous.length < MOST_PICKS ? [...previous, placeId] : previous;
  });
  return { picked, toggle, full: picked.length >= MOST_PICKS };
}

export function PickBox({ placeId, name, picks }) {
  const number = picks.picked.indexOf(placeId) + 1;
  return <label className="assistant-pick">
    <input type="checkbox" checked={number > 0} disabled={number === 0 && picks.full} aria-label={`Pick ${name}`}
      onChange={() => picks.toggle(placeId)} />
    {number > 0 && <span>{number}</span>}
  </label>;
}

// Previews the ticked places as one plan, in tick order. Adding them together is not connected yet.
export default function PlanThese({ tripId, windowId, timeZone, places }) {
  const destination = useDestination(tripId);
  const [preview, setPreview] = useState(null);
  const [busy, setBusy] = useState('');
  const [message, setMessage] = useState('');
  const picks = places.map(place => place.placeId).join(',');

  useEffect(() => { setPreview(null); setMessage(''); }, [picks]);

  async function check(destinationId) {
    setBusy('preview');
    setMessage('');
    setPreview(null);
    try {
      const context = await readContext(tripId, windowId);
      const stops = places.map(place => ({ placeId: place.placeId, destinationId: Number(destinationId),
        visitMinutes: visitMinutesFor(place, context) }));
      const result = await api.previewPlan(tripId, { context, stops });
      if (!['READY', 'REVIEW_REQUIRED'].includes(result.status) || result.visits?.length !== stops.length)
        throw new Error(result.reasons?.join(' ') || 'These places could not be planned.');
      setPreview(result);
    } catch (error) {
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  async function start() {
    setBusy('loading');
    setMessage('');
    try {
      const id = await destination.pick();
      if (id != null) await check(id);
    } catch (error) {
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  return <div className="assistant-plan">
    {!preview && !destination.choosing && <button type="button" disabled={!!busy} onClick={start}>
      {busy ? 'Checking…' : `Plan these (${places.length})`}</button>}
    {destination.choosing && !preview && <DestinationChoice destination={destination} busy={busy} onCheck={check} />}
    {message && <p role="status">{message}</p>}
    {preview && <>
      <PlanPreview preview={preview} timeZone={timeZone ?? preview.visits[0].timeZone} busy={busy} stale="not-ready"
        onUse={() => {}} onAdd={() => {}} />
      <p role="status">Adding these places together isn’t available yet.</p></>}
  </div>;
}
