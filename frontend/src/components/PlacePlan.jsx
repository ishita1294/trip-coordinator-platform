import { useState } from 'react';
import * as api from '../api/assistantApi.js';
import PlanPreview from './PlanPreview.jsx';
import { roundUpToFive } from '../utils/visitTimes.js';
import { addPlan, DestinationChoice, readContext, STALE_NOTICE, useDestination, visitMinutesFor } from './PlanSetup.jsx';

export default function PlacePlan({ tripId, windowId, timeZone, place, onAdded }) {
  const destination = useDestination(tripId);
  const [preview, setPreview] = useState(null);
  const [submission, setSubmission] = useState(null);
  const [added, setAdded] = useState(false);
  const [busy, setBusy] = useState('');
  const [message, setMessage] = useState('');

  async function check(destinationId, startsAt, notice = '') {
    setBusy('preview');
    setMessage(notice);
    setPreview(null);
    setSubmission(null);
    try {
      const context = await readContext(tripId, windowId);
      // A card from a reopened chat has no saved times: its start comes from the live plan.
      const stop = { placeId: place.placeId, destinationId: Number(destinationId), visitMinutes: visitMinutesFor(place, context) };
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
      const id = await destination.pick();
      if (id != null) await check(id, place.visitStartsAt);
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
      if (await addPlan(tripId, submission, [place.placeId], onAdded)) {
        setPreview(null);
        setAdded(true);
      } else {
        await check(destination.destinationId, place.visitStartsAt, STALE_NOTICE);
      }
    } catch (error) {
      setMessage(error.message);
    } finally {
      setBusy('');
    }
  }

  if (added) return <p role="status">Added to your plan</p>;
  return <div className="assistant-plan">
    {!preview && !destination.choosing && <button type="button" disabled={!!busy} onClick={start}>{busy ? 'Checking…' : 'Plan this'}</button>}
    {destination.choosing && !preview
      && <DestinationChoice destination={destination} busy={busy} onCheck={id => check(id, place.visitStartsAt)} />}
    {message && <p role="status">{message}</p>}
    {preview && <PlanPreview preview={preview} timeZone={timeZone ?? preview.visits[0].timeZone} busy={busy} stale=""
      onUse={(placeId, at) => check(destination.destinationId, at)} onAdd={add} />}
  </div>;
}
