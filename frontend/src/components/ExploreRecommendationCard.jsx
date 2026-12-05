import { debugOn } from '../utils/debugMode.js';
import { aboutTravel, checksLabel, minutesPhrase, routeMinutes } from '../utils/planPreview.js';
import { isNeighbourhood } from '../utils/areaHints.js';
import { dateKey, formatTime, isAllDay } from '../utils/dateFormat.js';
const safeLink = uri => /^https?:\/\//i.test(uri || '') ? uri : undefined;
const modeText = { WALK: 'on foot', DRIVE: 'by car', TRANSIT: 'by transit' };
const categories = { movie_theater: 'Cinema', performing_arts_theater: 'Theatre', amusement_center: 'Games & entertainment',
  hindu_temple: 'Temple', shopping_mall: 'Shopping centre', womens_clothing_store: 'Fashion', clothing_store: 'Fashion',
  sportswear_store: 'Sportswear', flea_market: 'Flea market', cafe: 'Café', coffee_shop: 'Coffee shop' };
const placeCategory = place => categories[place.primaryType] || place.primaryType?.replaceAll('_', ' ') || (isNeighbourhood(place)
  ? 'neighbourhood' : 'Category not verified');
const CHECK_TAGS = [
  ['Check opening hours', ['OPENING_HOURS_UNKNOWN', 'OPENING_HOURS_OUTSIDE_COVERAGE', 'OPEN_WINDOW_UNVERIFIED',
    'LATE_NIGHT_OPENING_UNVERIFIED', 'NIGHTTIME_ACCESS_UNVERIFIED']],
  ['Check entry', ['ADMISSION_UNVERIFIED']],
  ['Check the route', ['ROUTE_WARNING', 'RETURN_ROUTE_WARNING', 'OUTBOUND_ROUTE_UNKNOWN', 'RETURN_ROUTE_UNKNOWN',
    'RETURN_TIMING_UNVERIFIED', 'EARLIER_RETURN_UNVERIFIED', 'ROUTING_PROVIDER_UNAVAILABLE']],
  ['Check when your earlier plan ends', ['EXPECTED_END_UNVERIFIED']],
];
export function checkTags(candidate) {
  const codes = new Set((candidate.reasons || []).map(reason => reason.code));
  const opensAt = (candidate.reasons || []).find(reason => reason.code === 'OPENS_LATER')?.detail;
  const checks = CHECK_TAGS.filter(([, wanted]) => wanted.some(code => codes.has(code))).map(([text, wanted]) => hoursText(text, wanted,
    codes));
  return (opensAt ? [opensAt, ...checks] : checks).join(' · ');
}

/** Hours Google did not list are not a problem, so that case alone reads "Opening hours not listed"; other hours reasons keep "Check". */
function hoursText(text, wanted, codes) {
  const onlyNotListed = codes.has('OPENING_HOURS_UNKNOWN') && wanted.every(code => code === 'OPENING_HOURS_UNKNOWN' || !codes.has(code));
  return text === 'Check opening hours' && onlyNotListed ? 'Opening hours not listed' : text;
}

function availabilityNote(candidate, openEnded) {
  if (openEnded) {
    if (!candidate.outbound) return 'Travel could not be checked — verify before going.';
    if (candidate.reasons?.some(r => r.code === 'MINIMUM_DURATION_NOT_MET')) return 'Closes too soon for your requested visit.';
    if (candidate.openingHoursEvidence === 'CLOSED_AT_ARRIVAL') return 'Closed at your estimated arrival.';
    if (candidate.openingHoursEvidence === 'OPENS_LATER') return candidate.reasons?.find(r => r.code === 'OPENS_LATER')?.detail || null;
    if (candidate.reasons?.some(r =>
      r.code === 'LATE_NIGHT_OPENING_UNVERIFIED')) return 'Late-night opening is unverified — check before going.';
    if (candidate.reasons?.some(r => ['ROUTE_WARNING',
      'LATE_NIGHT_ACCESS_UNVERIFIED'].includes(r.code))) return 'Travel or access needs checking — see details before going.';
    if (candidate.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL') {
      return candidate.reasons?.some(r => r.code === 'ADMISSION_UNVERIFIED')
        ? 'Open when you arrive; check entry or ticket availability.'
        : 'Opening hours show open when you arrive.';
    }
    return 'Opening hours are unverified — check before going.';
  }
  if (candidate.status === 'INFEASIBLE') return 'Does not fit this plan — see the timing constraints.';
  if (candidate.status === 'CONDITIONAL') return checkTags(candidate) || null;
  return candidate.availableVisitMinutes != null
    ? `Up to ${minutesPhrase(candidate.availableVisitMinutes)} to visit before your next commitment.` : null;
}

const dayOf = (instant, zone) => dateKey(instant, zone);
const clockOf = (instant, zone) => formatTime(instant, { zone });

export function hoursForDay(hours, reference, zone) {
  const when = new Date(reference);
  const intervals = hours?.intervals;
  if (Number.isNaN(when.getTime()) || !Array.isArray(intervals) || !intervals.length) return 'Opening hours not listed';
  const day = dayOf(when, zone);
  if (!day) return 'Opening hours not listed';
  const todays = intervals
    .map(item => ({ opens: new Date(item.opensAt), closes: new Date(item.closesAt) }))
    .filter(item => !Number.isNaN(item.opens.getTime()) && !Number.isNaN(item.closes.getTime()))
    .filter(item => dayOf(item.opens, zone) <= day && dayOf(new Date(item.closes.getTime() - 1), zone) >= day)
    .sort((a, b) => a.opens - b.opens);
  if (!todays.length) return 'Opening hours not listed';
  if (todays.some(item => isAllDay(item.opens, item.closes))) return 'Open 24 hours';
  return `Open ${todays.map(item => `${clockOf(item.opens, zone)}-${clockOf(item.closes, zone)}`).join(', ')}`;
}

export default function ExploreRecommendationCard({ candidate, openEnded, timeZone, minimumVisitMinutes, checked, compareDisabled,
  onCompare, time, attribution, noNextCommitment = false, extras = null, areaHint = null }) {
  const { place } = candidate, back = candidate.returnPlan?.route;
  const travel = routeMinutes(candidate.outbound), onward = routeMinutes(back);
  const baseNote = noNextCommitment && candidate.status==='FEASIBLE' && candidate.availableVisitMinutes!=null
    ? `Up to ${minutesPhrase(candidate.availableVisitMinutes)} within your selected window.` : availabilityNote(candidate, openEnded);
  const opensAt = candidate.reasons?.find(reason => reason.code === 'OPENS_LATER')?.detail;
  const withOpens = opensAt && !String(baseNote || '').includes(opensAt) ? [opensAt, baseNote].filter(Boolean).join(' · ') : baseNote;
  const hoursNotListed = candidate.status === 'FEASIBLE' && candidate.reasons?.some(reason => reason.code === 'OPENING_HOURS_UNKNOWN');
  const note = hoursNotListed ? ['Opening hours not listed', withOpens].filter(Boolean).join(' · ') : withOpens;
  const developer = debugOn();
  const shownReasons = (candidate.reasons || []).filter(reason => developer || reason.code !== 'NO_ONWARD_COMMITMENT');
  const evidence = candidate.explanationKind === 'SCHEDULE_FACTS' ? candidate.explanation : null;
  const sources = [...(place.attributions || []), ...(candidate.outbound?.attributions || []), ...(back?.attributions || [])];
  return <article className="explore-card explore-recommendation">
    <h3>{place.name}</h3>
    <p className="explore-muted">{placeCategory(place)}</p>
    {areaHint && <p className="explore-muted explore-area-hint">{areaHint}</p>}
    {(place.rating != null || place.reviewCount != null)
      && <p className="explore-reputation">{place.rating != null && `${place.rating} / 5`}{place.rating != null
      && place.reviewCount != null && ' · '}{place.reviewCount != null && `${place.reviewCount.toLocaleString()} reviews`}</p>}
    <p className="explore-visit-time">{travel == null ? 'Travel time not verified'
      : `${aboutTravel(travel)} ${modeText[candidate.outbound.mode] || 'to get there'}`}</p>
    {note && <p className={`explore-availability ${candidate.status === 'INFEASIBLE' ? 'is-infeasible' : ''}`}>{note}</p>}
    {extras}
    <label><input type="checkbox" checked={checked} disabled={compareDisabled} onChange={event =>
      onCompare(event.target.checked)} /> Compare this destination</label>
    {safeLink(place.mapsUri) && <p><a href={safeLink(place.mapsUri)} target="_blank" rel="noreferrer">View on Google Maps ↗</a></p>}
    <details className="explore-details"><summary>Timing, checks & sources{candidate.reasons?.length
      ? ` (${checksLabel(candidate.reasons.length)})` : ''}</summary>
      <p>{place.address}</p>
      {developer && evidence && <p className="explore-original-evidence">{evidence}</p>}
      {!openEnded && <dl className="explore-travel-metrics">
        {!noNextCommitment && <div><dt>Travel to next commitment</dt><dd>{onward == null ? 'Unverified'
          : `${onward} min${modeText[back?.mode]?' '+modeText[back.mode]:''}` +
          `${candidate.returnPlan?.timingVerified ? '' : ' (timing unverified)'}`}</dd></div>}
        <div><dt>Total travel</dt><dd>{noNextCommitment ? travel == null ? 'Unverified' : `${travel} min` : travel == null
          || onward == null ? 'Not fully verified'
          : `${travel + onward} min${candidate.returnPlan?.timingVerified ? '' : ' (partly unverified)'}`}</dd></div>
        <div><dt>Available visit</dt><dd>{candidate.availableVisitMinutes == null ? 'Unverified'
          : `${candidate.availableVisitMinutes} min — not a required duration`}</dd></div>
        <div><dt>Visit times</dt><dd>{time(candidate.visitStartsAt,timeZone)} – {time(candidate.visitEndsAt,timeZone)}</dd></div>
      </dl>}
      <p>{minimumVisitMinutes != null ? `Your minimum visit: ${minimumVisitMinutes} min.`
        : 'No minimum visit requested.'} {place.verifiedDuration
        ? `Documented required duration: ${place.verifiedDuration} (${place.durationSource}).`
        : 'Required activity duration is not known.'}</p>
      {candidate.returnPlan
        && <p>Leave by {time(candidate.returnPlan.latestDepartureAt,timeZone)}{!candidate.returnPlan.timingVerified && ' (unverified)'};
      reach your commitment by {time(candidate.returnPlan.requiredArrivalAt,timeZone)}.</p>}
      {candidate.outbound && <p>Estimated arrival: {time(candidate.outbound.arrivalAt,
        timeZone)} · {candidate.outbound.distanceMeters} metres</p>}
      {shownReasons.length > 0 && <ul>{shownReasons.map(reason => <li key={reason.code}>{reason.detail}</li>)}</ul>}
      {[...new Set([...(candidate.outbound?.warnings || []), ...(back?.warnings || [])])].map(warning => <p key={warning}>{warning}</p>)}
      <p>{hoursForDay(place.hours, candidate.visitStartsAt || candidate.outbound?.arrivalAt, place.timeZone || timeZone)}</p>
      {developer && <p>Classification: {openEnded ? candidate.suitability : candidate.status}.</p>}
      {developer && <p>Google category: {place.primaryType || 'Unknown'}; supporting types: {(place.types || []).join(', ')
        || 'Unknown'}.</p>}
      <p>Times shown in {timeZone
        || `${Intl.DateTimeFormat().resolvedOptions().timeZone} (device display timezone, not verified destination evidence)`}.</p>
    </details>
    {sources.length > 0 && <p className="explore-attribution">{attribution(sources)}</p>}
  </article>;
}
