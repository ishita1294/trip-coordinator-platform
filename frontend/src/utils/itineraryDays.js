import { dateKey, formatTime } from './dateFormat.js';
import { zoneTimeLabel } from './timeZones.js';

export const MIN_FREE_MINUTES = 30;
/** A safety limit so a mistaken date range can never produce thousands of day headings. */
const MOST_DAYS = 400;
const SHOWN_WINDOW_STATUS = ['NEEDS_ROUTE_EVALUATION', 'ESTIMATED_AVAILABILITY', 'READY', 'CALENDAR_NEEDS_TIMEZONE'];

export function cleanTitle(title) {
  const label = /\s*[([]\s*(?:replacement|replaced|amended|updated)\s*[)\]]/gi;
  const cleaned = String(title || '').replace(label, '').replace(/\s{2,}/g, ' ').trim();
  return cleaned || String(title || '').trim();
}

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

function localMinutes(from, to) {
  return (Date.parse(`${to}Z`) - Date.parse(`${from}Z`)) / 60000;
}

export function usableWindows(windows) {
  return (windows || []).filter(window => SHOWN_WINDOW_STATUS.includes(window.status)
    && window.localEarliestStart && window.localLatestEnd
    && localMinutes(window.localEarliestStart, window.localLatestEnd) >= MIN_FREE_MINUTES);
}

export const DAY_STARTS_AT = '09:00';
/** ...until this local time. These match the default Explore hours; one named place so the screen has no hidden "10 PM". */
export const DAY_ENDS_AT = '22:00';

function nextDate(date) {
  return new Date(Date.parse(`${date}T12:00:00Z`) + 86400000).toISOString().slice(0, 10);
}

export function dayBounds(date, hours) {
  const day = hours?.overrides?.[date] || hours;
  const start = String(day?.dayStart || DAY_STARTS_AT).slice(0, 5);
  const end = String(day?.dayEnd || DAY_ENDS_AT).slice(0, 5);
  const endDate = day?.endDayOffset === 1 ? nextDate(date) : date;
  return { start: `${date}T${start}:00`, end: `${endDate}T${end}:00` };
}

function localTimeIn(zone, moment) {
  if (!zone || !moment) return '';
  try {
    return new Date(moment).toLocaleString('sv-SE', { timeZone: zone, hourCycle: 'h23' }).replace(' ', 'T');
  } catch {
    return '';
  }
}

function mustBeThereAt(item) {
  const reservation = item.reservation;
  return localTimeIn(reservation?.scheduleTimeZone, reservation?.requiredArrivalAt) || item.startDateTime || '';
}

export function overlapWarning(item, allItems) {
  const itemStart = item.startDateTime || '';
  const itemEnd = item.endDateTime || itemStart;
  const clash = allItems.find(other => {
    if (other.id === item.id || other.flexibility !== 'FIXED') return false;
    const busyFrom = mustBeThereAt(other);
    const busyTo = other.endDateTime || other.startDateTime || '';
    if (!busyFrom || !itemStart) return false;
    return itemStart < busyTo && (itemEnd > busyFrom || itemStart >= busyFrom);
  });
  if (!clash) return null;
  const arrival = bookingFacts(clash)?.arrivalTime;
  return `Overlaps ${cleanTitle(clash.title)}${arrival ? ` (arrive by ${arrival})` : ''}`;
}

function freeGap(from, to) {
  return { kind: 'free', at: from, window: { localEarliestStart: from, localLatestEnd: to } };
}

/**
 * Works out the free gaps of one day. We walk through the bookings in start order and remember the LATEST end seen so far,
 * so a booking that overlaps another one (a clash) can never make the time after it look free. A gap runs from that latest
 * end to the next booking's arrive-by time, and the last gap runs to the end of the day. Gaps that are too short are dropped.
 */
function freeGapsOfDay(date, items, hours) {
  const bounds = dayBounds(date, hours);
  const dayEnd = bounds.end;
  let busyUntil = bounds.start;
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
 * Gives every day one kind of label. A day whose bookings name no city takes the city of the other days in the same time zone, when
 * those days all name the same one (so a day in a named city is not shown as "Western European time" beside its neighbours). When the days
 * of a zone name different cities, or none do, nothing is borrowed and the day keeps the zone's own short name.
 */
function shareCityAcrossSameZone(cities, zones, dates) {
  const namedInZone = new Map();
  for (const date of dates) {
    const zone = zones.get(date);
    if (!zone || !cities.has(date)) continue;
    if (!namedInZone.has(zone)) namedInZone.set(zone, new Set());
    namedInZone.get(zone).add(cities.get(date));
  }
  for (const date of dates) {
    const names = namedInZone.get(zones.get(date));
    if (!cities.has(date) && names?.size === 1) cities.set(date, [...names][0]);
  }
}

export function buildItineraryDays({ tripStart, tripEnd, items, windows, hours }) {
  const byDay = new Map(datesBetween(tripStart, tripEnd).map(date => [date, []]));
  const zones = new Map();
  const cities = new Map();
  for (const item of items || []) {
    const date = dateKey(item.startDateTime) || '';
    if (!byDay.has(date)) byDay.set(date, []);
    byDay.get(date).push({ kind: 'item', at: item.startDateTime || '', item });
    const city = item.activity?.destination?.name;
    if (city && !cities.has(date)) cities.set(date, city);
    const zone = item.reservation?.scheduleTimeZone || item.timeZone;
    if (zone && !zones.has(date)) zones.set(date, zone);
  }
  for (const window of usableWindows(windows)) {
    const date = dateKey(window.localEarliestStart);
    if (byDay.get(date)?.length && window.timeZone && !zones.has(date)) zones.set(date, window.timeZone);
  }
  for (const [date, entries] of byDay) {
    if (entries.length) entries.push(...freeGapsOfDay(date, entries.map(entry => entry.item), hours));
  }
  shareCityAcrossSameZone(cities, zones, [...byDay.keys()]);
  return [...byDay.keys()].sort().map(date => ({
    date,
    timeZone: zones.get(date) || null,
    city: cities.get(date) || null,
    entries: byDay.get(date).sort((first, second) => String(first.at).localeCompare(String(second.at))),
  }));
}

export function dayZoneNote(day) {
  if (day.city) return day.city;
  return day.timeZone ? zoneTimeLabel(day.timeZone, new Date(`${day.date}T12:00:00Z`)) : '';
}

const placeName = place => (place?.name || place?.address || '').trim();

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

export function arrivalLine(item) {
  const facts = bookingFacts(item);
  if (!facts) return '';
  const when = facts.arrivalTime ? `${facts.arrivalLabel} ${facts.arrivalTime}` : '';
  return [when, facts.meetingPoint].filter(Boolean).join(', ');
}

export function isManualItem(item) {
  return !item?.reservation;
}
