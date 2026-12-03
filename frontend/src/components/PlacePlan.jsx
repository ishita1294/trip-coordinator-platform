import { useState } from 'react';
import * as api from '../api/assistantApi.js';
import { sendFeedback } from '../api/recommendationsApi.js';
import PlanPreview from './PlanPreview.jsx';
import { roundUpToFive } from '../utils/visitTimes.js';
import { suggestedVisitMinutes } from './ExploreActivityPlan.jsx';

const STALE_NOTICE = 'Your start point was out of date, so the plan was checked again. Review it and add when ready.';
const WINDOW_GONE = 'Your free time has changed. Ask again to get places for the new time.';

export default function PlacePlan({ tripId, windowId, timeZone, place, onAdded }) {
  const [destinations, setDestinations] = useState([]);
  const [destinationId, setDestinationId] = useState('');
  const [choosing, setChoosing] = useState(false);
  const [preview, setPreview] = useState(null);
  const [submission, setSubmission] = useState(null);
  const [added, setAdded] = useState(false);
  const [busy, setBusy] = useState('');
  const [message, setMessage] = useState('');
  // A card from a reopened chat has no saved times: its start comes from the live plan and its length from the saved answer.
  const savedMinutes = place.visitStartsAt && Math.round((Date.parse(place.visitEndsAt) - Date.parse(place.visitStartsAt)) / 60000);

  async function check(destination, startsAt, notice = '') {
    setBusy('preview');
    setMessage(notice);
    setPreview(null);
    setSubmission(null);
    try {
      const context = await api.readPlanContext(tripId, windowId).catch(error => {
        throw error.status === 400 ? new Error(WINDOW_GONE) : error;
      });
      const stop = { placeId: place.placeId, destinationId: Number(destination),
        visitMinutes: savedMinutes || place.visitMinutes || suggestedVisitMinutes(null, context.minimumVisitMinutes) };
      if (startsAt) stop.visitAt = new Date(roundUpToFive(Date.parse(startsAt))).toISOString();
      const plan = { context, stops: [stop] };
      const result = await api.previewPlan(tripId, plan);
      if (!['READY', 'REVIEW_REQUIRED'].includes(result.status) || result.visits?.length !== 1)
        throw new Error(result.reasons?.join(' ') || 'This place could not be planned.');
      setPreview(result);
      setSubmission({ requestId: crypto.randomUUID(), explicitlyApproved: true, previewToken: result.token, plan });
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
      const found = await api.readDestinations(tripId);
      if (found.length === 0) {
        setMessage('Add a destination to this trip first.');
        return;
      }
      setDestinations(found);
      if (found.length > 1) {
        setChoosing(true);
        return;
      }
      setDestinationId(String(found[0].id));
      await check(found[0].id, place.visitStartsAt);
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
      const saved = await api.applyPlan(tripId, submission);
      if (saved.requestId !== submission.requestId || saved.itineraryItemIds?.length !== 1)
        throw new Error('The save response was incomplete.');
      setPreview(null);
      setAdded(true);
      onAdded?.();
      // Best effort: a failed feedback note must not undo the add.
      sendFeedback(tripId, { placeId: place.placeId, action: 'added' }).catch(() => {});
    } catch (error) {
      if (error.code === 'PREVIEW_STALE') {
        await check(destinationId, place.visitStartsAt, STALE_NOTICE);
        return;
      }
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  if (added) return <p role="status">Added to your plan</p>;
  return <div className="assistant-plan">
    {!preview && !choosing && <button type="button" disabled={!!busy} onClick={start}>{busy ? 'Checking…' : 'Plan this'}</button>}
    {choosing && !preview && <p>
      <label>Destination <select value={destinationId} onChange={event => setDestinationId(event.target.value)}>
        <option value="">Choose…</option>
        {destinations.map(destination => <option key={destination.id} value={destination.id}>{destination.name}</option>)}
      </select></label>
      <button type="button" disabled={!destinationId || !!busy} onClick={() => check(destinationId, place.visitStartsAt)}>
        Check plan</button>
    </p>}
    {message && <p role="status">{message}</p>}
    {preview && <PlanPreview preview={preview} timeZone={timeZone ?? preview.visits[0].timeZone} busy={busy} stale=""
      onUse={(placeId, at) => check(destinationId, at)} onAdd={add} />}
  </div>;
}
