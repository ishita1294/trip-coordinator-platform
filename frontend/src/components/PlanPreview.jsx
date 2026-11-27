import {
  USUAL_HOURS_NOTE, clock, durationText, fiveMinuteClock, minutesPhrase, planAction, routeMinutes, suggestionText,
} from '../utils/planPreview.js';
import { localTimeText, zoneLabel } from '../utils/visitTimes.js';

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

function ClashBox({ clashes, visits, timeZone, minimumMinutes, onApply }) {
  return <section className="explore-clash-box" aria-label="This plan doesn't fit">
    <h4>This plan doesn't fit</h4>
    {clashes.map(clash => {
      const { main, others } = clashChoices(clash, timeZone, minimumMinutes, visits);
      return <div className="explore-clash" key={`${clash.firstPlaceId}-${clash.secondPlaceId}`}>
        <p className="explore-problem">{clash.sentence}</p>
        {main && <p><button type="button" onClick={() => onApply(main.changes)}>{main.label}</button></p>}
        {others.length > 0 && <p className="explore-other-options">Other options: {others.map((option, i) => <span key={option.label}>
          {i > 0 && ' · '}<a href="#options" onClick={event => { event.preventDefault(); onApply(option.changes); }}>{option.label}</a>
            </span>)}</p>}
      </div>;
    })}
  </section>;
}

/** One visit in the preview: its rounded time, whether it works (or why not, with a one-click better time), and exact travel. */
function PreviewVisit({ visit, clashes, onUse }) {
  const problems = visit.problems || [];
  const markers = clashes.filter(c => c.firstPlaceId === visit.placeId || c.secondPlaceId === visit.placeId)
    .map(c => c.firstPlaceId === visit.placeId ? c.secondName : c.firstName);
  return <li>
    <strong>{visit.name}</strong>: {fiveMinuteClock(visit.startsAt, visit.timeZone)} –
    {' '}{fiveMinuteClock(visit.endsAt, visit.timeZone)} · {zoneLabel(visit.timeZone)}
    {problems.length === 0 && markers.length === 0 && <p className="explore-fits">✓ Fits</p>}
    {problems.map((problem, i) => <p className="explore-problem" key={i}>{problem}</p>)}
    {markers.map((name, i) => <p className="explore-problem" key={`clash-${i}`}>Clashes with {name} - see below</p>)}
    {visit.suggestedAt && <p><button type="button" onClick={() => onUse(visit.placeId, visit.suggestedAt)}>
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

export default function PlanPreview({ preview, timeZone, busy, stale, minimumMinutes, onUse, onApply, onAdd }) {
  const action = planAction(preview);
  const clashes = preview.clashes || [];
  return <div aria-label="Activity plan preview">
    {preview.start?.repositioning && <p>Travel to your starting point: {minutesPhrase(routeMinutes(preview.start.repositioning))}
      · {preview.start.repositioning.mode}</p>}
    <ol>{preview.visits.map(v => <PreviewVisit key={v.placeId} visit={v} clashes={clashes} onUse={onUse} />)}</ol>
    {clashes.length > 0 && <ClashBox clashes={clashes} visits={preview.visits} timeZone={timeZone} minimumMinutes={minimumMinutes}
      onApply={onApply} />}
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
      <button type="button" disabled={!!busy || !!stale} onClick={onAdd}>Add anyway</button></>}
    {action === 'ready' && <><p>Times are estimates. Add rechecks current availability, travel and opening hours and saves the
      complete plan or nothing.</p>
      <button type="button" disabled={!!busy || !!stale} onClick={onAdd}>Add selected activities to itinerary</button>
      {preview.visits.some(v => v.usualHours) && <p>{USUAL_HOURS_NOTE}</p>}</>}
  </div>;
}
