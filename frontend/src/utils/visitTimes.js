import { localDateTime, localInstant } from './exploreTime';

const FIVE_MINUTES = 5 * 60 * 1000;

/** "Sample City time" for a zone such as "Area/Sample_City": shown next to a visit time so the traveller knows which clock it is. */
export function zoneLabel(zone) {
  if (!zone) return 'time zone not known yet';
  return `${zone.split('/').pop().replace(/_/g, ' ')} time`;
}

export const roundUpToFive = ms => Math.ceil(ms / FIVE_MINUTES) * FIVE_MINUTES;

const toLocalText = (ms, zone) => localDateTime(new Date(ms).toISOString(), zone).slice(0, 16);

/**
 * The free starting value for a new place's "Visit at" box: the end of the latest place already chosen, or the start of the free
 * window for the first one, rounded up to 5 minutes. No travel time is added: this costs nothing, and Preview does the real check.
 * Gives '' when it cannot be worked out, so the box is left for the traveller to fill in.
 */
export function suggestVisitTime(rows, windowStart, zone) {
  try {
    const ends = rows.filter(row => row.visitAt).map(row => Date.parse(localInstant(row.visitAt, zone)) + Number(row.visitMinutes) * 60000)
      .filter(Number.isFinite);
    const base = ends.length ? Math.max(...ends) : windowStart ? Date.parse(localInstant(windowStart, zone)) : NaN;
    return Number.isFinite(base) ? toLocalText(roundUpToFive(base), zone) : '';
  } catch { return ''; }
}

export function plannedStops(rows, zone) {
  const stops = rows.map(row => {
    if (!row.visitAt) throw new Error('Choose a visit time for each selected activity.');
    const visitAt = localInstant(row.visitAt, zone);
    if (Date.parse(visitAt) % FIVE_MINUTES !== 0) throw new Error('Visit times must be on a 5-minute mark, such as 11:05.');
    return { placeId: row.placeId, destinationId: Number(row.destinationId), visitMinutes: Number(row.visitMinutes), visitAt };
  });
  return stops.sort((a, b) => Date.parse(a.visitAt) - Date.parse(b.visitAt));
}

export function planStartInstant(windowStart, zone, nowMs = Date.now()) {
  if (!windowStart) throw new Error('The start of this free window is not known. Choose the window again.');
  const wanted = Math.max(Date.parse(localInstant(windowStart, zone)), nowMs + 60000);
  return new Date(Math.ceil(wanted / 60000) * 60000).toISOString();
}

export function backToBackStops(rows, zone) {
  const byTime = [...rows];
  try {
    byTime.sort((a, b) => Date.parse(localInstant(a.visitAt, zone)) - Date.parse(localInstant(b.visitAt, zone)));
  } catch { return rows.map(plainStop); }
  return byTime.map(plainStop);
}
const plainStop = row => ({ placeId: row.placeId, destinationId: Number(row.destinationId), visitMinutes: Number(row.visitMinutes) });

/**
 * Visit times (local wall times by place) taken from a back-to-back plan. Each start is the arrival rounded up to 5 minutes, and each
 * next arrival is counted from the previous rounded end, so rounding never makes a later visit impossible to reach.
 */
export function backToBackTimes(visits, zone) {
  const times = {};
  let previousEnd = 0;
  visits.forEach((visit, i) => {
    const travel = Date.parse(visit.inbound.arrivalAt) - Date.parse(visit.inbound.departureAt);
    const start = roundUpToFive(i === 0 ? Date.parse(visit.startsAt) : previousEnd + travel);
    times[visit.placeId] = toLocalText(start, zone);
    previousEnd = roundUpToFive(start + visit.visitMinutes * 60000);
  });
  return times;
}

export const localTimeText = (instant, zone) => toLocalText(Date.parse(instant), zone);
