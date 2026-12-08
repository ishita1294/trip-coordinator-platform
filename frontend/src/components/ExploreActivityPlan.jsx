import { isAreaPlace } from '../utils/areaHints.js';
import { useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi';
import {
  backToBackStops, backToBackTimes, localTimeText, plannedStops, planStartInstant, suggestVisitTime, zoneLabel,
} from '../utils/visitTimes';
import { localDateTime } from '../utils/exploreTime';
import { sendFeedback } from '../api/recommendationsApi.js';
import { proposePlan } from '../api/proposalsApi.js';
import PlanPreview from './PlanPreview.jsx';
import { plainLimitMessage } from '../utils/plainLimitMessage.js';
import { debugOn } from '../utils/debugMode.js';

export { planAction, USUAL_HOURS_NOTE } from '../utils/planPreview.js';

// A new search or travel mode keeps the chosen places and times, so the key is only trip, traveller and window.
export const planPanelKey = (tripId, userId, opportunityId) => `${tripId}:${userId}:${opportunityId}`;

const USUAL_VISIT_MINUTES = { restaurant: 60, cafe: 45, coffee_shop: 30, bakery: 20, museum: 90, art_gallery: 60, park: 60,
  hindu_temple: 45, shopping_mall: 90, market: 60, tourist_attraction: 75 };
const DEFAULT_VISIT_MINUTES = 60;
export const suggestedVisitMinutes = (place, minimum) => minimum ?? USUAL_VISIT_MINUTES[place?.primaryType] ?? DEFAULT_VISIT_MINUTES;
export function suggestedPlanStart(window) {
  if (!window?.earliestStart || !window.timeZone) return '';
  const start = Math.max(Date.now(), Date.parse(window.earliestStart));
  return localDateTime(new Date(start).toISOString(), window.timeZone);
}
export const withoutHidden = (candidates, hiddenIds) => candidates.filter(c => !hiddenIds.has(c.place.id));
const busyText = { add: 'Rechecking and adding the complete plan…', preview: 'Checking the complete ordered plan…',
  backToBack: 'Checking the places one after another…', propose: 'Proposing the plan to the group…' };
async function read(response) {
  const data = await response.json();
  if (!response.ok) {
    const error = new Error(plainLimitMessage(data, { developer: debugOn() }) || data.detail || data.message
      || 'The activity plan could not be verified.');
    error.code = data.code;
    throw error;
  }
  return data;
}

// Extends the existing free-window search; preview never saves anything.
// Add refreshes the complete plan on the server before saving all visits together.
export default function ExploreActivityPlan({ tripId, context, candidates, timeZone, onAdded, isGroup, onProposed, suggestedStart = '', stale = '',
  initialRows = [], onRowsChange, startPlace = null }) {
  const [stops, setStops] = useState(initialRows), [droppedNote, setDroppedNote] = useState('');
  const [destinations, setDestinations] = useState([]), [destinationError, setDestinationError] = useState('');
  const [preview, setPreview] = useState(null), [error, setError] = useState(''), [busy, setBusy] = useState('');
  const [added, setAdded] = useState(null), [submission, setSubmission] = useState(null), [attempted, setAttempted] = useState(false);
  const stopsRef = useRef(initialRows), planRef = useRef(null), request = useRef(null), generation = useRef(0), active = useRef(true),
    submitting = useRef(false);
  const unique = [...new Map(candidates.map(c => [c.place.id, c])).values()];
  const [destinationsLoaded, setDestinationsLoaded] = useState(false), [tripFacts, setTripFacts] = useState(null);
  const [newDestination, setNewDestination] = useState({ name: '', country: '' }), [savingDestination,
    setSavingDestination] = useState(false);
  const onlyDestinationId = destinations.length === 1 ? String(destinations[0].id) : '';
  const [chosenDestinationId, setChosenDestinationId] = useState(''), [changingDestination, setChangingDestination] = useState(false);
  const startsOn = chosenDestinationId || onlyDestinationId;
  const startCity = startPlace?.city?.trim() || '', startCountry = startPlace?.country?.trim() || '';
  useEffect(() => {
    active.current = true;
    const controller = new AbortController();
    apiFetch(`/api/trips/${tripId}/destinations`, { signal: controller.signal }).then(read)
      .then(data => { if (!controller.signal.aborted) { setDestinations(Array.isArray(data) ? data : []); setDestinationsLoaded(true); } })
      .catch(e => { if (!controller.signal.aborted) setDestinationError(e.message); });
    apiFetch(`/api/trips/${tripId}`, { signal: controller.signal }).then(read)
      .then(trip => { if (!controller.signal.aborted) { setTripFacts(trip); setNewDestination(v => ({ ...v, name: v.name || trip.name
        || '' })); } })
      .catch(() => {});
    return () => { active.current = false; controller.abort(); request.current?.abort(); generation.current++; };
  }, [tripId]);
  // Trips made by hand have no destination, and activities must belong to one.
  async function saveDestination(event) {
    event.preventDefault();
    await createDestination(newDestination.name.trim(), newDestination.country.trim());
  }
  async function createDestination(name, country) {
    setDestinationError(''); setSavingDestination(true);
    try {
      const saved = await read(await apiFetch(`/api/trips/${tripId}/destinations`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name, country, arrivalDate: tripFacts.startDate, departureDate: tripFacts.endDate, timezone: timeZone }),
      }));
      setDestinations(list => [...list, saved]);
      setChosenDestinationId(String(saved.id)); setChangingDestination(false);
      change(stopsRef.current.map(row => ({ ...row, destinationId: String(saved.id) })));
      return true;
    } catch (e) { setDestinationError(e.message); return false; } finally { setSavingDestination(false); }
  }
  const adding = destinations.find(d => String(d.id) === startsOn);
  useEffect(() => {
    generation.current++; request.current?.abort(); setPreview(null); setError(''); setSubmission(null); setAttempted(false);
    if (!submitting.current) setBusy('');
  }, [context]);
  useEffect(() => { onRowsChange?.(stops); }, [stops]);
  useEffect(() => { if (stale) { generation.current++; request.current?.abort(); setPreview(null); setSubmission(null); } }, [stale]);
  const candidateIds = unique.map(c => c.place.id).join('|');
  useEffect(() => {
    const kept = stopsRef.current.filter(row => unique.some(c => c.place.id === row.placeId));
    if (kept.length === stopsRef.current.length) return;
    const left = stopsRef.current.filter(row => !kept.includes(row)).map(row => row.name || 'A selected place');
    setDroppedNote(`Not in the new results, so taken off your plan: ${left.join(', ')}.`);
    change(kept);
  }, [candidateIds]);
  function newRow(place) {
    return { placeId: place.id, name: place.name, visitMinutes: suggestedVisitMinutes(place, context.minimumVisitMinutes),
      destinationId: startsOn,
      visitAt: suggestVisitTime(stopsRef.current.map(row => ({ ...row })), suggestedStart, timeZone) };
  }
  useEffect(() => {
    function select(event) {
      const id = event.detail?.placeId, found = unique.find(c => c.place.id === id);
      if (!found || stopsRef.current.some(s => s.placeId === id) || stopsRef.current.length >= 5) return;
      change([...stopsRef.current, newRow(found.place)]);
      planRef.current?.scrollIntoView?.({ block: 'nearest' });
    }
    window.addEventListener('explore-plan-add', select);
    return () => window.removeEventListener('explore-plan-add', select);
  });
  function change(next) {
    stopsRef.current = next;
    if (submitting.current) return;
    // An edit invalidates the old preview and any late response from it.
    generation.current++; request.current?.abort(); request.current = null;
    setBusy(''); setPreview(null); setError(''); setSubmission(null); setAttempted(false); setAdded(null); setStops(next);
  }
  async function assess() {
    if (submitting.current) return;
    request.current?.abort(); const controller = new AbortController(); request.current = controller;
    const version = ++generation.current; setBusy('preview'); setError(''); setPreview(null); setSubmission(null); setAttempted(false);
    stopsRef.current = stopsRef.current.map(row => ({ ...row, changed: false })); setStops(stopsRef.current);
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      const requestedAt = planStartInstant(suggestedStart, timeZone);
      if (!stops.length || stops.some(s => !s.destinationId || !Number.isInteger(Number(s.visitMinutes)) || Number(s.visitMinutes) < 1
        || Number(s.visitMinutes) > 1440))
        throw new Error('Choose a destination and a 1–1440 minute visit for each selected activity.');
      const ordered = plannedStops(stops, timeZone);
      const plan = { context: { ...context, continuation: null, evaluatedPlaceIds: [],
        startContext: { ...context.startContext, requestedAt } },
        stops: ordered };
      const data = await read(await apiFetch(`/api/trips/${tripId}/explore/plan/preview`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(plan), signal: controller.signal,
      }));
      if (version !== generation.current || !active.current) return;
      if (!['READY', 'REVIEW_REQUIRED'].includes(data.status) || !Array.isArray(data.visits) || !Array.isArray(data.reasons)
          || data.status === 'READY' && (!data.token || !data.expiresAt || data.visits.length !== stops.length
            || data.visits.some((v, i) => v.placeId !== ordered[i].placeId || v.visitMinutes !== ordered[i].visitMinutes)))
        throw new Error('The backend did not return the complete ordered plan. Nothing was added.');
      setPreview(data);
      setSubmission({ requestId: crypto.randomUUID(), explicitlyApproved: true, previewToken: data.token, plan });
    } catch (e) { if (version === generation.current && active.current) setError(e.name === 'AbortError'
      ? 'Plan preview cancelled or timed out. Nothing was added.' : e.message); }
    finally { clearTimeout(timer); if (version === generation.current && active.current) setBusy(''); }
  }
  function applyChanges(changes) {
    change(stopsRef.current.map(row => {
      const found = changes.find(c => c.placeId === row.placeId);
      return found ? { ...row, ...found, changed: true } : row;
    }));
  }
  function useSuggestedTime(placeId, instant) {
    applyChanges([{ placeId, visitAt: localTimeText(instant, timeZone) }]);
  }
  async function planBackToBack() {
    if (submitting.current) return;
    request.current?.abort(); const controller = new AbortController(); request.current = controller;
    const version = ++generation.current; setBusy('backToBack'); setError(''); setPreview(null); setSubmission(null); setAttempted(false);
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      const requestedAt = planStartInstant(suggestedStart, timeZone);
      if (!stops.length || stops.some(s => !s.destinationId || !Number.isInteger(Number(s.visitMinutes)) || Number(s.visitMinutes) < 1))
        throw new Error('Choose a destination and a visit length for each selected activity.');
      const plan = { context: { ...context, continuation: null, evaluatedPlaceIds: [], startContext: { ...context.startContext,
        requestedAt } },
        stops: backToBackStops(stops, timeZone) };
      const data = await read(await apiFetch(`/api/trips/${tripId}/explore/plan/preview`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(plan), signal: controller.signal,
      }));
      if (version !== generation.current || !active.current) return;
      if (!Array.isArray(data.visits) || data.visits.length !== stops.length)
        throw new Error((data.reasons || []).join(' ') || 'The places could not be planned one after another.');
      const times = backToBackTimes(data.visits, timeZone);
      const next = stopsRef.current.map(row => ({ ...row, visitAt: times[row.placeId] ?? row.visitAt, changed: true }));
      stopsRef.current = next; setStops(next);
    } catch (e) { if (version === generation.current && active.current) setError(e.name === 'AbortError'
      ? 'The check was cancelled or timed out. No times were changed.' : e.message); }
    finally { clearTimeout(timer); if (version === generation.current && active.current) setBusy(''); }
  }
  function tellServerAdded() {
    stops.forEach(s => sendFeedback(tripId, { placeId: s.placeId, action: 'added' }).catch(() => {}));
  }
  async function add() {
    if (submitting.current || !submission || preview?.status !== 'READY') return;
    if (!attempted && Date.parse(preview.expiresAt) <= Date.now()) {
      setError('This preview expired. Preview the selected activities again.'); return; }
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
      if (active.current && version === generation.current) { const lastEnd = preview.visits?.map(v => v.endsAt).sort().at(-1);
        setAdded(data); setPreview(null); tellServerAdded(); onAdded?.(data, lastEnd); }
    } catch (e) { if (active.current && version === generation.current) setError(e.code === 'PREVIEW_STALE'
      ? e.message : `${e.name === 'AbortError' ? 'The save response timed out; its outcome is unknown.'
      : e.message} No automatic retry was made. Retry Add without changing the plan to reuse its submission ID, `
      + 'or refresh availability after a stale-plan rejection.'); }
    finally { clearTimeout(timer); submitting.current = false; if (active.current) setBusy(''); }
  }
  async function propose() {
    if (submitting.current || preview?.status !== 'READY') return;
    const version = generation.current;
    let proposed = 0;
    submitting.current = true; setBusy('propose'); setError('');
    try {
      for (const visit of preview.visits) {
        await proposePlan(tripId, {
          title: 'Explore stop', // the server replaces it
          startDateTime: localTimeText(visit.startsAt, visit.timeZone),
          endDateTime: localTimeText(visit.endsAt, visit.timeZone),
          timeZone: visit.timeZone,
          placeId: visit.placeId,
          warnings: visit.warnings,
          destinationId: stops.find(s => s.placeId === visit.placeId).destinationId,
        });
        proposed++;
      }
      if (active.current && version === generation.current) { setPreview(null); onProposed?.(); }
    } catch (e) {
      if (active.current && version === generation.current) {
        if (proposed > 0) {
          setPreview(null);
          setError(`${proposed} of ${preview.visits.length} places were proposed; the rest weren't. ${e.message}`);
        } else setError(e.message);
      }
    }
    finally { submitting.current = false; if (active.current) setBusy(''); }
  }
  return <section className="explore-card" aria-label="Selected activity plan" ref={planRef}>
    <h3>Add to itinerary</h3>
    <p>Choose up to five activities, when you want to be at each and how long to stay. Nothing is added until you approve the preview.</p>
    {droppedNote && <p role="status" className="explore-muted">{droppedNote}</p>}
    {destinationError && <p role="alert">{destinationError}</p>}
    {adding && !changingDestination && <p className="explore-muted">
      Adding to {adding.name}{adding.country ? `, ${adding.country}` : ''} - {' '}
      <a href="#destination" onClick={event => {
        event.preventDefault();
        setNewDestination({ name: adding.name || '', country: adding.country || '' });
        setChangingDestination(true);
      }}>change</a></p>}
    {destinationsLoaded && (!destinations.length || changingDestination) && <form className="explore-field"
      aria-label="Add the trip's destination" onSubmit={saveDestination}>
      <p>{changingDestination ? 'Save another destination for these activities.'
        : 'This trip has no destination yet. Activities are added to a destination, so confirm one and save it.'}
        {startCity && startCountry ? ' Grey suggestions come from your starting point.' : ''}
        {' '}It uses the trip's dates
        and the time zone of this free window ({timeZone || 'not known yet'}).</p>
      <label className="explore-field">Destination name<input required value={newDestination.name} placeholder={startCity}
        onChange={e => setNewDestination(v => ({ ...v, name: e.target.value }))}/></label>
      <label className="explore-field">Country<input required value={newDestination.country} placeholder={startCountry}
        onChange={e => setNewDestination(v => ({ ...v, country: e.target.value }))}/></label>
      <button type="submit" disabled={savingDestination || !timeZone || !tripFacts?.startDate || !newDestination.name.trim()
        || !newDestination.country.trim()}>
        Save destination</button>
    </form>}
    <fieldset disabled={!!busy || !!added} style={{ border: 0, padding: 0 }}>
      <legend>Select activities</legend>
      {unique.map(c => <label key={c.place.id} className="explore-check"><input type="checkbox"
        aria-label={`Plan ${c.place.name}`} checked={stops.some(s => s.placeId === c.place.id)}
        disabled={!stops.some(s => s.placeId === c.place.id) && stops.length >= 5}
        onChange={e => change(e.target.checked ? [...stops, newRow(c.place)]
          : stops.filter(s => s.placeId !== c.place.id))}/>{c.place.name}</label>)}
      {stops.length > 0 && <>
        <ol>{stops.map((s, i) => <li key={s.placeId}>
          <strong>{unique.find(c => c.place.id === s.placeId)?.place.name || s.name || 'Selected activity'}</strong>
          <div className="explore-grid">
            <label className="explore-field">Visit at<span>{zoneLabel(timeZone)}</span><input type="datetime-local" step="300" required
              value={s.visitAt || ''} onChange={e => change(stops.map((row, j) => j === i ? { ...row, visitAt: e.target.value,
                changed: false } : row))}/>
              {s.changed && <span className="explore-muted">changed - preview again</span>}</label>
            <label className="explore-field">Visit duration (minutes){isAreaPlace(unique.find(c => c.place.id === s.placeId)?.place)
              && <span className="explore-muted">Suggested length for a walk around the area; change it if you like</span>}
                <input type="number" min="1" max="1440" step="1" required value={s.visitMinutes}
              onChange={e => change(stops.map((row, j) => j === i ? { ...row, visitMinutes: e.target.value } : row))}/></label>
            <label className="explore-field">Trip destination<select required value={s.destinationId}
              onChange={e => change(stops.map((row, j) => j === i ? { ...row, destinationId: e.target.value } : row))}>
              <option value="">Choose an existing destination</option>{destinations.map(d => <option key={d.id}
                value={d.id}>{d.name} · {d.timezone || 'Timezone not established'}</option>)}
            </select></label>
          </div>
        </li>)}</ol>
        <button type="button" onClick={assess} disabled={!timeZone || !destinations.length || !!stale}
          title={stale ? 'Search again first' : undefined}>
          Preview selected activities</button>{' '}
        <button type="button" onClick={planBackToBack} disabled={!timeZone || !destinations.length || !!stale}
          title={stale ? 'Search again first' : undefined}>
          Plan back to back</button>
        <p className="explore-muted">
"Plan back to back" fills the times by visiting the places one after another from the start of the window.
</p>
      </>}
    </fieldset>
    {busy && <p role="status">{busyText[busy]}</p>}
    {error && <p role="alert">{error}</p>}
    {preview && <PlanPreview preview={preview} timeZone={timeZone} busy={busy} stale={stale}
      minimumMinutes={context.minimumVisitMinutes} onUse={useSuggestedTime}
      onApply={applyChanges} onAdd={add} onPropose={isGroup ? propose : undefined} />}
    {added && <p role="status">Added {
      added.itineraryItemIds.length} planned activities to the itinerary. No provider booking or reservation was created.</p>}
  </section>;
}
