import { dateKey, formatTime } from './dateFormat.js';
import { zoneTimeLabel } from './timeZones.js';

/** Free gaps shorter than this are not worth showing. */
export const MIN_FREE_MINUTES = 30;
/** A safety limit so a mistaken date range can never produce thousands of day headings. */
const MOST_DAYS = 400;
/** Window states that mean "there is real free time here" (the others are blocked or need a question answered first). */
const SHOWN_WINDOW_STATUS = ['NEEDS_ROUTE_EVALUATION', 'ESTIMATED_AVAILABILITY', 'READY', 'CALENDAR_NEEDS_TIMEZONE'];

/**
 * Removes labels such as "(REPLACEMENT)" that documents add to a booking name. This only changes what is shown;
 * the stored title is untouched.
 */
export function cleanTitle(title) {
  const label = /\s*[([]\s*(?:replacement|replaced|amended|updated)\s*[)\]]/gi;
  const cleaned = String(title || '').replace(label, '').replace(/\s{2,}/g, ' ').trim();
  return cleaned || String(title || '').trim();
}

/** Every calendar date from start to end inclusive ("2026-11-10"), or an empty list when the range is unusable. */
export function datesBetween(start, end) {
  const first = Date.parse(`${start}T12:00:00Z`);
  const last = Date.parse(`${end}T12:00:00Z`);
  if (!Number.isFinite(first) || !Number.isFinite(last) || last < first) return [];
  const days = [];
  for (let moment = first; moment <= last && days.length < MOST_DAYS; moment += 86400000) {
    days.push(new Date(moment).toISOString().slice(0, 10));
  }
  return days;
}

/** Minutes between two local values (same clock, no zone); NaN when either is missing. */
function localMinutes(from, to) {
  return (Date.parse(`${to}Z`) - Date.parse(`${from}Z`)) / 60000;
}

/** Keeps the free windows worth showing: real free time, long enough, with readable local start and end. */
export function usableWindows(windows) {
  return (windows || []).filter(window => SHOWN_WINDOW_STATUS.includes(window.status)
    && window.localEarliestStart && window.localLatestEnd
    && localMinutes(window.localEarliestStart, window.localLatestEnd) >= MIN_FREE_MINUTES);
}

/** Free time on a day is counted from this local time... */
export const DAY_STARTS_AT = '09:00';
/** ...until this local time. These match the default Explore hours; one named place so the screen has no hidden "10 PM". */
export const DAY_ENDS_AT = '22:00';

/** An exact moment ("...Z") written as local clock time in the given zone ("2026-11-12T18:15:00"); '' if the zone is unknown. */
function localTimeIn(zone, moment) {
  if (!zone || !moment) return '';
  try {
    return new Date(moment).toLocaleString('sv-SE', { timeZone: zone, hourCycle: 'h23' }).replace(' ', 'T');
  } catch {
    return '';
  }
}

/** When a booking really begins for the traveller: its "arrive by" time if it has one, otherwise its start time. */
function mustBeThereAt(item) {
  const reservation = item.reservation;
  return localTimeIn(reservation?.scheduleTimeZone, reservation?.requiredArrivalAt) || item.startDateTime || '';
}

/** One free gap, shaped like the free windows the rest of the screen already understands. */
function freeGap(from, to) {
  return { kind: 'free', at: from, window: { localEarliestStart: from, localLatestEnd: to } };
}

/**
 * Works out the free gaps of one day. We walk through the bookings in start order and remember the LATEST end seen so far,
 * so a booking that overlaps another one (a clash) can never make the time after it look free. A gap runs from that latest
 * end to the next booking's arrive-by time, and the last gap runs to the end of the day. Gaps that are too short are dropped.
 */
function freeGapsOfDay(date, items) {
  const dayEnd = `${date}T${DAY_ENDS_AT}:00`;
  let busyUntil = `${date}T${DAY_STARTS_AT}:00`;
  const gaps = [];
  const addGap = to => {
    if (localMinutes(busyUntil, to) >= MIN_FREE_MINUTES) gaps.push(freeGap(busyUntil, to));
  };
  for (const item of [...items].sort((first, second) => mustBeThereAt(first).localeCompare(mustBeThereAt(second)))) {
    const begins = mustBeThereAt(item);
    if (!Number.isFinite(localMinutes(busyUntil, begins))) continue;
    addGap(begins < dayEnd ? begins : dayEnd);
    const ends = item.endDateTime || item.startDateTime;
    if (ends > busyUntil) busyUntil = ends;
  }
  addGap(dayEnd);
  return gaps;
}

/**
 * Builds one entry per trip day (including empty days and any day an item falls on outside the trip). Each day lists its
 * bookings and free-time gaps in time order, plus the city and time zone known for that day. Free gaps are skipped for a
 * day that has no bookings, because "nothing planned yet" already says it.
 */
export function buildItineraryDays({ tripStart, tripEnd, items, windows }) {
  const byDay = new Map(datesBetween(tripStart, tripEnd).map(date => [date, []]));
  const zones = new Map();
  const cities = new Map();
  for (const item of items || []) {
    const date = dateKey(item.startDateTime) || '';
    if (!byDay.has(date)) byDay.set(date, []);
    byDay.get(date).push({ kind: 'item', at: item.startDateTime || '', item });
    const city = item.activity?.destination?.name;
    if (city && !cities.has(date)) cities.set(date, city);
    const zone = item.reservation?.scheduleTimeZone;
    if (zone && !zones.has(date)) zones.set(date, zone);
  }
  // The server's windows are only used to learn a day's time zone; the free gaps shown are worked out above from the bookings.
  for (const window of usableWindows(windows)) {
    const date = dateKey(window.localEarliestStart);
    if (byDay.get(date)?.length && window.timeZone && !zones.has(date)) zones.set(date, window.timeZone);
  }
  for (const [date, entries] of byDay) {
    if (entries.length) entries.push(...freeGapsOfDay(date, entries.map(entry => entry.item)));
  }
  return [...byDay.keys()].sort().map(date => ({
    date,
    timeZone: zones.get(date) || null,
    city: cities.get(date) || null,
    entries: byDay.get(date).sort((first, second) => String(first.at).localeCompare(String(second.at))),
  }));
}

/**
 * The note beside a day heading: the city when that day's bookings name one (for example "Jaipur"), otherwise the
 * time zone in plain words such as "India time (GMT+5:30)", otherwise nothing. A city is never worked out from the
 * time-zone name, because a zone covers many places.
 */
export function dayZoneNote(day) {
  if (day.city) return day.city;
  return day.timeZone ? zoneTimeLabel(day.timeZone, new Date(`${day.date}T12:00:00Z`)) : '';
}

/** Words for a place: its name when there is one, otherwise its address, otherwise nothing. */
const placeName = place => (place?.name || place?.address || '').trim();

/**
 * Collects the facts a traveller needs about a booking: when they must be there, where to meet, where it ends, the
 * booking reference and provider. Anything the document did not give is simply left out (null).
 */
export function bookingFacts(item) {
  const reservation = item?.reservation;
  if (!reservation) return null;
  const zone = reservation.scheduleTimeZone || null;
  const meetingPoint = placeName(reservation.structuredLocation) || (reservation.location || '').trim() || null;
  const arrivalTime = reservation.requiredArrivalAt ? formatTime(reservation.requiredArrivalAt, { zone, fallback: '' }) : '';
  return {
    arrivalTime: arrivalTime || null,
    // The booking data has no field saying "this is a pickup", so we never guess from the wording of the place.
    arrivalLabel: 'Arrive by',
    meetingPoint,
    dropOff: placeName(reservation.endingLocation) || null,
    reference: reservation.confirmationNumber || null,
    provider: reservation.provider || null,
    zone,
    documentId: reservation.confirmedBookingSource?.documentId ?? reservation.documentId ?? null,
  };
}

/** The short line shown under a card title: "Pickup 5:00 AM, Hotel lobby"; '' when neither is known. */
export function arrivalLine(item) {
  const facts = bookingFacts(item);
  if (!facts) return '';
  const when = facts.arrivalTime ? `${facts.arrivalLabel} ${facts.arrivalTime}` : '';
  return [when, facts.meetingPoint].filter(Boolean).join(', ');
}

/** True for an item the traveller added by hand: it is not tied to a booking document, so it can be edited and removed here. */
export function isManualItem(item) {
  return !item?.reservation;
}
