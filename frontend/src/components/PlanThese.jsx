import { useEffect, useState } from 'react';
import PlanPreview from './PlanPreview.jsx';
import {
  addPlan, DestinationChoice, previewChecked, previewEdit, readContext, STALE_NOTICE, submissionFor, useDestination, visitMinutesFor,
} from './PlanSetup.jsx';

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

// Previews the ticked places as one plan, in tick order, and adds them together.
export default function PlanThese({ tripId, windowId, startAt = null, startPlaceId = null, timeZone, places, onAdded }) {
  const destination = useDestination(tripId);
  const [preview, setPreview] = useState(null);
  const [submission, setSubmission] = useState(null);
  const [added, setAdded] = useState(false);
  const [busy, setBusy] = useState('');
  const [message, setMessage] = useState('');
  const picks = places.map(place => place.placeId).join(',');

  useEffect(() => { setPreview(null); setAdded(false); setMessage(''); }, [picks]);

  async function check(destinationId, notice = '') {
    setBusy('preview');
    setMessage(notice);
    setPreview(null);
    setSubmission(null);
    try {
      const context = await readContext(tripId, windowId, startAt, startPlaceId);
      const stops = places.map(place => ({ placeId: place.placeId, destinationId: Number(destinationId),
        visitMinutes: visitMinutesFor(place, context) }));
      const plan = { context, stops };
      const result = await previewChecked(tripId, plan, 'These places could not be planned.');
      setPreview(result);
      setSubmission(submissionFor(result, plan));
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

  async function edit(placeId, change) {
    setBusy('preview');
    setMessage('');
    try {
      const next = await previewEdit(tripId, submission.plan, preview, placeId, change, timeZone ?? preview.visits[0].timeZone);
      setPreview(next.result);
      setSubmission(submissionFor(next.result, next.plan));
    } catch (error) {
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  async function add() {
    setBusy('add');
    setMessage('');
    try {
      if (await addPlan(tripId, submission, places.map(place => place.placeId), onAdded)) {
        setPreview(null);
        setAdded(true);
      } else {
        await check(destination.destinationId, STALE_NOTICE);
      }
    } catch (error) {
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  if (added) return <p role="status">Added to your plan</p>;
  return <div className="assistant-plan">
    {!preview && !destination.choosing && <button type="button" disabled={!!busy} onClick={start}>
      {busy ? 'Checking…' : `Plan these (${places.length})`}</button>}
    {destination.choosing && !preview && <DestinationChoice destination={destination} busy={busy} onCheck={check} />}
    {message && <p role="status">{message}</p>}
    {preview && <PlanPreview preview={preview} timeZone={timeZone ?? preview.visits[0].timeZone} busy={busy} stale=""
      onUse={() => {}} onEdit={edit} onAdd={add} />}
  </div>;
}
