import { useState } from 'react';
import {
  USUAL_HOURS_NOTE, clock, durationText, fiveMinuteClock, minutesPhrase, planAction, routeMinutes, suggestionText,
} from '../utils/planPreview.js';
import { localTimeText, roundUpToFive, zoneLabel } from '../utils/visitTimes.js';

function clashChoices(clash, timeZone, minimumMinutes, visits) {
  const first = visits.find(v => v.placeId === clash.firstPlaceId);
  const second = visits.find(v => v.placeId === clash.secondPlaceId);
  const at = instant => localTimeText(instant, timeZone);
  const shownFirst = instant => suggestionText(instant, first?.startsAt ?? instant, first?.timeZone ?? timeZone);
  const shownSecond = instant => suggestionText(instant, second?.startsAt ?? instant, second?.timeZone ?? timeZone);
  const moveFirst = clash.firstMovesTo && { placeId: clash.firstPlaceId, visitAt: at(clash.firstMovesTo) };
  const moveSecond = clash.secondMovesTo && { placeId: clash.secondPlaceId, visitAt: at(clash.secondMovesTo) };
  const shorter = clash.shorterMinutes && clash.shorterMinutes >= (minimumMinutes || 0)
    && { placeId: clash.firstPlaceId, visitAt: at(clash.shorterStartsAt), visitMinutes: clash.shorterMinutes };
  const both = moveFirst && moveSecond;
  const main = both
    ? { label: `Fix: ${clash.firstName} at ${shownFirst(clash.firstMovesTo)}, ${clash.secondName} at ${shownSecond(clash.secondMovesTo)}`,
      changes: [moveFirst, moveSecond] }
    : moveSecond
      ? { label: `Fix: move ${clash.secondName} to ${shownSecond(clash.secondMovesTo)}`, changes: [moveSecond], only: 'second' }
      : shorter && { label: `Fix: shorten ${clash.firstName} to ${shorter.visitMinutes} min, ${shownFirst(clash.shorterStartsAt)}`,
        changes: [shorter], only: 'shorter' };
  const others = [
    moveFirst && { label: `Only change ${clash.firstName} (${shownFirst(clash.firstMovesTo)})`, changes: [moveFirst] },
    moveSecond && main?.only !== 'second' && { label: `Only move ${clash.secondName} (${shownSecond(clash.secondMovesTo)})`,
      changes: [moveSecond] },
    shorter && main?.only !== 'shorter' && { label: `Shorten ${clash.firstName} to ${shorter.visitMinutes} min`, changes: [shorter] },
  ].filter(Boolean);
  return { main, others };
}

// For consecutive stops: the later one starts before you can get there from the earlier one.
function arriveSentence(clash, visits) {
  const i = visits.findIndex(v => v.placeId === clash.firstPlaceId);
  const first = visits[i], second = visits[i + 1];
  if (second?.placeId !== clash.secondPlaceId) return clash.sentence;
  return `${second.name} starts at ${fiveMinuteClock(second.startsAt, second.timeZone)}, before you can arrive from ${first.name}: `
    + `it ends at ${fiveMinuteClock(first.endsAt, first.timeZone)} and the trip takes ${minutesPhrase(routeMinutes(second.inbound))}.`;
}

function ClashBox({ clashes, visits, timeZone, minimumMinutes, say, onApply }) {
  return <section className="explore-clash-box" aria-label="This plan doesn't fit">
    <h4>This plan doesn't fit</h4>
    {clashes.map(clash => {
      const { main, others } = clashChoices(clash, timeZone, minimumMinutes, visits);
      return <div className="explore-clash" key={`${clash.firstPlaceId}-${clash.secondPlaceId}`}>
        <p className="explore-problem">{say(clash)}</p>
        {main && <p><button type="button" onClick={() => onApply(main.changes)}>{main.label}</button></p>}
        {others.length > 0 && <p className="explore-other-options">Other options: {others.map((option, i) => <span key={option.label}>
          {i > 0 && ' · '}<a href="#options" onClick={event => { event.preventDefault(); onApply(option.changes); }}>{option.label}</a>
            </span>)}</p>}
      </div>;
    })}
  </section>;
}

// Start and length inputs, with the same fields as the Explore tab. A change is sent when the traveller leaves the field.
function VisitEdit({ visit, busy, onEdit }) {
  const shownStart = localTimeText(new Date(roundUpToFive(Date.parse(visit.startsAt))).toISOString(), visit.timeZone);
  const [start, setStart] = useState(shownStart);
  const [minutes, setMinutes] = useState(String(visit.visitMinutes));
  function save() {
    const change = {};
    if (start && start !== shownStart) change.start = start;
    const length = Number(minutes);
    if (Number.isInteger(length) && length >= 1 && length <= 1440 && length !== visit.visitMinutes) change.minutes = length;
    if (change.start || change.minutes) onEdit(visit.placeId, change);
  }
  return <div className="explore-grid">
    <label className="explore-field">Visit at<span>{zoneLabel(visit.timeZone)}</span>
      <input type="datetime-local" step="300" value={start} disabled={!!busy}
        onChange={e => setStart(e.target.value)} onBlur={save} /></label>
    <label className="explore-field">Visit duration (minutes)
      <input type="number" min="1" max="1440" step="1" value={minutes} disabled={!!busy}
        onChange={e => setMinutes(e.target.value)} onBlur={save} /></label>
  </div>;
}

/** One visit in the preview: its rounded time, whether it works (or why not, with a one-click better time), and exact travel. */
function PreviewVisit({ visit, clashes, busy, say, onUse, onEdit }) {
  const problems = (visit.problems || []).map(problem => say(clashes.find(c => c.sentence === problem)) ?? problem);
  const markers = clashes.filter(c => c.firstPlaceId === visit.placeId || c.secondPlaceId === visit.placeId)
    .map(c => c.firstPlaceId === visit.placeId ? c.secondName : c.firstName);
  return <li>
    <strong>{visit.name}</strong>: {fiveMinuteClock(visit.startsAt, visit.timeZone)} –
    {' '}{fiveMinuteClock(visit.endsAt, visit.timeZone)} · {zoneLabel(visit.timeZone)}
    {onEdit && <VisitEdit key={`${visit.startsAt}|${visit.visitMinutes}`} visit={visit} busy={busy} onEdit={onEdit} />}
    {problems.length === 0 && markers.length === 0 && <p className="explore-fits">✓ Fits</p>}
    {problems.map((problem, i) => <p className="explore-problem" key={i}>{problem}</p>)}
    {markers.map((name, i) => <p className="explore-problem" key={`clash-${i}`}>Clashes with {name} - see below</p>)}
    {visit.suggestedAt && <p><button type="button" onClick={() => onUse?.(visit.placeId, visit.suggestedAt)}>
      Use {suggestionText(visit.suggestedAt, visit.startsAt, visit.timeZone)}</button></p>}
    {visit.inbound.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
    {visit.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
    <details><summary>Details</summary>
      <p>Visit {minutesPhrase(visit.visitMinutes)} · Incoming travel {minutesPhrase(routeMinutes(visit.inbound))} · {visit.inbound.mode}</p>
      <p>Travel departure {clock(visit.inbound.departureAt, visit.timeZone)};
        arrival {clock(visit.inbound.arrivalAt, visit.timeZone)} · {visit.timeZone}.
        {visit.inbound.mode === 'TRANSIT' && ' Transit waiting is included in the plan’s elapsed time.'}</p>
    </details>
  </li>;
}

export default function PlanPreview({ preview, timeZone, busy, stale, minimumMinutes, onUse, onApply, onEdit, onAdd, onPropose }) {
  const action = planAction(preview);
  const clashes = preview.clashes || [];
  // The Explore tab keeps the planner's sentence; the editable plans word consecutive clashes by arrival.
  const say = clash => clash && (onEdit ? arriveSentence(clash, preview.visits) : clash.sentence);
  return <div aria-label="Activity plan preview">
    {preview.start?.repositioning && <p>Travel to your starting point: {minutesPhrase(routeMinutes(preview.start.repositioning))}
      · {preview.start.repositioning.mode}</p>}
    <ol>{preview.visits.map(v => <PreviewVisit key={v.placeId} visit={v} clashes={clashes} busy={busy} say={say}
      onUse={onUse} onEdit={onEdit} />)}</ol>
    {clashes.length > 0 && <ClashBox clashes={clashes} visits={preview.visits} timeZone={timeZone} minimumMinutes={minimumMinutes}
      say={say} onApply={onApply} />}
    {preview.onward && <p>Travel to the next commitment: {minutesPhrase(routeMinutes(preview.onward))} · {preview.onward.mode}.
      Arrival {fiveMinuteClock(preview.onward.arrivalAt, timeZone)};
      required by {clock(preview.requiredArrivalAt, timeZone)} · {timeZone}.</p>}
    {preview.onward?.attributions?.map((a, i) => <p key={i} className="explore-attribution">{a.name}</p>)}
    {preview.remainingSeconds != null
      && <p>Free after your last visit: {durationText(preview.remainingSeconds / 60)}</p>}
    {(preview.planReasons ?? preview.reasons).map((reason, i) => <p role="status" key={i}>{reason}</p>)}
    {action === 'anyway' && <><p>Nothing stops this plan, but check these before you go:</p>
      <ul>{preview.visits.flatMap(v => (v.warnings || []).map((w, i) =>
        <li key={`${v.placeId}-${i}`}>{v.name}: {w}</li>))}</ul>
      <p>Times are estimates. The checks are saved on the itinerary items so you still see them on the day.</p>
      <button type="button" disabled={!!busy || !!stale} onClick={onAdd}>Add anyway</button>
      {onPropose && <button type="button" disabled={!!busy || !!stale} onClick={onPropose}>Propose to the group</button>}</>}
    {action === 'ready' && <><p>Times are estimates. Add rechecks current availability, travel and opening hours and saves the
      complete plan or nothing.</p>
      <button type="button" disabled={!!busy || !!stale} onClick={onAdd}>Add selected activities to itinerary</button>
      {onPropose && <button type="button" disabled={!!busy || !!stale} onClick={onPropose}>Propose to the group</button>}
      {preview.visits.some(v => v.usualHours) && <p>{USUAL_HOURS_NOTE}</p>}</>}
  </div>;
}
