import { useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi';
import { localInstant } from '../utils/exploreTime';
import LocalDateTimeInput from './LocalDateTimeInput';
import { formatDayTime } from '../utils/dateFormat.js';

/** Shows an exact moment in the shared "Thu 12 Nov, 9:00 AM" format, in the given time zone. */
const clock = (instant, zone) => formatDayTime(instant, { zone });
const minutes = route => Math.ceil((Date.parse(route.arrivalAt) - Date.parse(route.departureAt)) / 60000);
async function read(response) {
  const data = await response.json();
  if (!response.ok) throw new Error(data.detail || data.message || 'The activity plan could not be verified.');
  return data;
}

// Extends the existing free-window search; preview never saves anything.
// Add refreshes the complete plan on the server before saving all visits together.
export default function ExploreActivityPlan({ tripId, context, candidates, timeZone, onAdded }) {
  const [stops, setStops] = useState([]), [starts, setStarts] = useState('');
  const [destinations, setDestinations] = useState([]), [destinationError, setDestinationError] = useState('');
  const [preview, setPreview] = useState(null), [error, setError] = useState(''), [busy, setBusy] = useState('');
  const [added, setAdded] = useState(null), [submission, setSubmission] = useState(null), [attempted, setAttempted] = useState(false);
  const request = useRef(null), generation = useRef(0), active = useRef(true), submitting = useRef(false);
  const unique = [...new Map(candidates.map(c => [c.place.id, c])).values()];
  useEffect(() => {
    active.current = true;
    const controller = new AbortController();
    apiFetch(`/api/trips/${tripId}/destinations`, { signal: controller.signal }).then(read)
      .then(data => { if (!controller.signal.aborted) setDestinations(Array.isArray(data) ? data : []); })
      .catch(e => { if (!controller.signal.aborted) setDestinationError(e.message); });
    return () => { active.current = false; controller.abort(); request.current?.abort(); generation.current++; };
  }, [tripId]);
  useEffect(() => {
    generation.current++; request.current?.abort(); setPreview(null); setError(''); setSubmission(null); setAttempted(false);
    if (!submitting.current) setBusy('');
  }, [context]);
  function change(next) {
    if (submitting.current) return;
    // An edit invalidates the old preview and any late response from it.
    generation.current++; request.current?.abort(); request.current = null;
    setBusy(''); setPreview(null); setError(''); setSubmission(null); setAttempted(false); setAdded(null); setStops(next);
  }
  function move(index, direction) {
    const next = [...stops], target = index + direction;
    [next[index], next[target]] = [next[target], next[index]]; change(next);
  }
  async function assess() {
    if (submitting.current) return;
    request.current?.abort(); const controller = new AbortController(); request.current = controller;
    const version = ++generation.current; setBusy('preview'); setError(''); setPreview(null); setSubmission(null); setAttempted(false);
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      const requestedAt = localInstant(starts, timeZone);
      if (Date.parse(requestedAt) <= Date.now()) throw new Error('Choose a future exploration start.');
      if (!stops.length || stops.some(s => !s.destinationId || !Number.isInteger(Number(s.visitMinutes)) || Number(s.visitMinutes) < 1 || Number(s.visitMinutes) > 1440))
        throw new Error('Choose a destination and a 1–1440 minute visit for each selected activity.');
      const plan = { context: { ...context, continuation: null, evaluatedPlaceIds: [],
        startContext: { ...context.startContext, requestedAt } },
        stops: stops.map(s => ({ placeId: s.placeId, destinationId: Number(s.destinationId), visitMinutes: Number(s.visitMinutes) })) };
      const data = await read(await apiFetch(`/api/trips/${tripId}/explore/plan/preview`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(plan), signal: controller.signal,
      }));
      if (version !== generation.current || !active.current) return;
      if (!['READY', 'REVIEW_REQUIRED'].includes(data.status) || !Array.isArray(data.visits) || !Array.isArray(data.reasons)
          || data.status === 'READY' && (!data.token || !data.expiresAt || data.visits.length !== stops.length
            || data.visits.some((v, i) => v.placeId !== stops[i].placeId || v.visitMinutes !== Number(stops[i].visitMinutes))))
        throw new Error('The backend did not return the complete ordered plan. Nothing was added.');
      setPreview(data);
      setSubmission({ requestId: crypto.randomUUID(), explicitlyApproved: true, previewToken: data.token, plan });
    } catch (e) { if (version === generation.current && active.current) setError(e.name === 'AbortError' ? 'Plan preview cancelled or timed out. Nothing was added.' : e.message); }
    finally { clearTimeout(timer); if (version === generation.current && active.current) setBusy(''); }
  }
  async function add() {
    if (submitting.current || !submission || preview?.status !== 'READY') return;
    if (!attempted && Date.parse(preview.expiresAt) <= Date.now()) { setError('This preview expired. Preview the selected activities again.'); return; }
    const version = generation.current;
    submitting.current = true; setBusy('add'); setError(''); setAttempted(true);
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), 75000);
    // Do not retry automatically or cancel a save just because the view changes.
    // If its response is lost, retry the same submission ID to recover the result without adding twice.
    try {
      const data = await read(await apiFetch(`/api/trips/${tripId}/explore/plan/apply`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(submission), signal: controller.signal,
      }));
      if (data.requestId !== submission.requestId || !Array.isArray(data.itineraryItemIds) || data.itineraryItemIds.length !== stops.length)
        throw new Error('The save response was incomplete. Keep this plan and retry Add with the same submission ID to check its outcome.');
      if (active.current && version === generation.current) { setAdded(data); setPreview(null); onAdded?.(data); }
    } catch (e) { if (active.current && version === generation.current) setError(`${e.name === 'AbortError' ? 'The save response timed out; its outcome is unknown.' : e.message} No automatic retry was made. Retry Add without changing the plan to reuse its submission ID, or refresh availability after a stale-plan rejection.`); }
    finally { clearTimeout(timer); submitting.current = false; if (active.current) setBusy(''); }
  }
  return <section className="explore-card" aria-label="Selected activity plan">
    <h3>Plan activities in this window</h3>
    <p>Choose up to five activities in order, with your visit duration for each. Nothing is added until you approve the preview.</p>
    {destinationError && <p role="alert">{destinationError}</p>}
    <fieldset disabled={!!busy || !!added} style={{ border: 0, padding: 0 }}>
      <legend>Select activities</legend>
      {unique.map(c => <label key={c.place.id} className="explore-field"><span><input type="checkbox"
        aria-label={`Plan ${c.place.name}`} checked={stops.some(s => s.placeId === c.place.id)}
        disabled={!stops.some(s => s.placeId === c.place.id) && stops.length >= 5}
        onChange={e => change(e.target.checked ? [...stops, { placeId: c.place.id, visitMinutes: context.minimumVisitMinutes ?? '', destinationId: '' }] : stops.filter(s => s.placeId !== c.place.id))}/>{c.place.name}</span></label>)}
      {stops.length > 0 && <>
        <LocalDateTimeInput label="Plan exploration start" value={starts} onChange={value => { change(stops); setStarts(value); }} help={`Time at the selected exploration starting point in ${timeZone || 'an unestablished timezone'}. No device timezone is assumed.`}/>
        <ol>{stops.map((s, i) => <li key={s.placeId}>
          <strong>{unique.find(c => c.place.id === s.placeId)?.place.name || 'Selected activity'}</strong>
          <div className="explore-grid">
            <label className="explore-field">Visit duration (minutes)<input type="number" min="1" max="1440" step="1" required value={s.visitMinutes}
              onChange={e => change(stops.map((row, j) => j === i ? { ...row, visitMinutes: e.target.value } : row))}/></label>
            <label className="explore-field">Trip destination<select required value={s.destinationId}
              onChange={e => change(stops.map((row, j) => j === i ? { ...row, destinationId: e.target.value } : row))}>
              <option value="">Choose an existing destination</option>{destinations.map(d => <option key={d.id} value={d.id}>{d.name} · {d.timezone || 'Timezone not established'}</option>)}
            </select></label>
          </div>
          <button type="button" disabled={i === 0} aria-label={`Move activity ${i + 1} earlier`} onClick={() => move(i, -1)}>Move earlier</button>{' '}
          <button type="button" disabled={i === stops.length - 1} aria-label={`Move activity ${i + 1} later`} onClick={() => move(i, 1)}>Move later</button>
        </li>)}</ol>
        <button type="button" onClick={assess} disabled={!timeZone || !destinations.length}>Preview selected activities</button>
      </>}
    </fieldset>
    {busy && <p role="status">{busy === 'add' ? 'Rechecking and adding the complete plan…' : 'Checking the complete ordered plan…'}</p>}
    {error && <p role="alert">{error}</p>}
    {preview && <div aria-label="Activity plan preview">
      {preview.start?.repositioning && <p>Travel to your starting point: {minutes(preview.start.repositioning)} minutes · {preview.start.repositioning.mode}</p>}
      <ol>{preview.visits.map(v => <li key={v.placeId}><strong>{v.name}</strong>: {clock(v.startsAt, v.timeZone)} – {clock(v.endsAt, v.timeZone)} · {v.timeZone}
        <p>Visit {v.visitMinutes} minutes · Incoming travel {minutes(v.inbound)} minutes · {v.inbound.mode}</p>
        <p>Travel departure {clock(v.inbound.departureAt, v.timeZone)}; arrival {clock(v.inbound.arrivalAt, v.timeZone)} · {v.timeZone}. Transit waiting is included in the plan’s elapsed time.</p>
        {v.inbound.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
        {v.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
      </li>)}</ol>
      {preview.onward && <p>Travel to the next commitment: {minutes(preview.onward)} minutes · {preview.onward.mode}. Arrival {clock(preview.onward.arrivalAt, timeZone)}; required by {clock(preview.requiredArrivalAt, timeZone)} · {timeZone}.</p>}
      {preview.onward?.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
      {preview.remainingSeconds != null && <p>Remaining free time after travel: {Math.floor(preview.remainingSeconds / 60)} minutes.</p>}
      {preview.reasons.map((reason, i) => <p role="status" key={i}>{reason}</p>)}
      {preview.status === 'READY' && <><p>Times are estimates. Add rechecks current availability, travel and opening hours and saves the complete plan or nothing.</p>
        <button type="button" disabled={!!busy} onClick={add}>Add selected activities to itinerary</button></>}
    </div>}
    {added && <p role="status">Added {added.itineraryItemIds.length} planned activities to the itinerary. No provider booking or reservation was created.</p>}
  </section>;
}
