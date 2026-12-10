import { useState } from 'react';
import PlanPreview from './PlanPreview.jsx';
import { roundUpToFive } from '../utils/visitTimes.js';
import {
  addPlan, DestinationChoice, previewChecked, previewEdit, readContext, STALE_NOTICE, submissionFor, useDestination, visitMinutesFor,
} from './PlanSetup.jsx';

export default function PlacePlan({ tripId, windowId, startAt = null, startPlaceId = null, timeZone, place, onAdded }) {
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
      const context = await readContext(tripId, windowId, startAt, startPlaceId);
      // A card from a reopened chat has no saved times: its start comes from the live plan.
      const stop = { placeId: place.placeId, destinationId: Number(destinationId), visitMinutes: visitMinutesFor(place, context) };
      if (startsAt) stop.visitAt = new Date(roundUpToFive(Date.parse(startsAt))).toISOString();
      const plan = { context, stops: [stop] };
      const result = await previewChecked(tripId, plan, 'This place could not be planned.');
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
      if (id != null) await check(id, place.visitStartsAt);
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
      onUse={(placeId, at) => check(destination.destinationId, at)} onEdit={edit} onAdd={add} />}
  </div>;
}
