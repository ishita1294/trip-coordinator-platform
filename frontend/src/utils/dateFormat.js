/**
 * The one place that turns dates and times into the wording travellers see.
 * Days read "Thu 12 Nov", times use the 24-hour clock and read "09:00" or "20:00", and both together read
 * "Thu 12 Nov, 20:00".
 * Seconds and ISO strings are never shown, so every screen looks the same. A zone code is only added by
 * formatDayTimeWithZone, for deadlines shown in the viewer's own zone.
 *
 * Two kinds of value are understood:
 *  - a local value without a zone ("2026-11-12T09:00" or "2026-11-12"): shown exactly as written, never shifted;
 *  - an exact moment ("2026-11-12T03:30:00Z" or with an offset): shown in the zone passed in, or in the
 *    device's zone when none is known.
 */
const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DAY_MS = 24 * 60 * 60 * 1000;
const LOCAL_VALUE = /^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?)?$/;

function localParts(value) {
  const match = LOCAL_VALUE.exec(String(value).trim());
  if (!match) return null;
  const [, year, month, day, hour, minute] = match;
  const weekday = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day))).getUTCDay();
  return { month: Number(month), day: Number(day), weekday, hour: hour == null ? null : Number(hour), minute: Number(minute) };
}

function instantParts(value, zone) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return null;
  try {
    const parts = Object.fromEntries(new Intl.DateTimeFormat('en-US', {
      timeZone: zone || undefined, hourCycle: 'h23', weekday: 'short', month: 'numeric', day: 'numeric',
      hour: 'numeric', minute: 'numeric',
    }).formatToParts(date).map(part => [part.type, part.value]));
    return {
      month: Number(parts.month), day: Number(parts.day), weekday: WEEKDAYS.indexOf(parts.weekday),
      hour: Number(parts.hour) % 24, minute: Number(parts.minute),
    };
  } catch {
    return null;
  }
}

function partsOf(value, zone) {
  if (value == null || value === '') return null;
  return localParts(value) || instantParts(value, zone);
}

const dayText = parts => `${WEEKDAYS[parts.weekday]} ${parts.day} ${MONTHS[parts.month - 1]}`;
const timeText = parts => `${String(parts.hour).padStart(2, '0')}:${String(parts.minute).padStart(2, '0')}`;

export function formatDay(value, { zone, fallback = 'Unknown' } = {}) {
  const parts = partsOf(value, zone);
  return parts ? dayText(parts) : fallback;
}

export function formatTime(value, { zone, fallback = 'Unknown' } = {}) {
  const parts = partsOf(value, zone);
  return parts && parts.hour != null ? timeText(parts) : fallback;
}

export function formatDayTime(value, { zone, fallback = 'Unknown' } = {}) {
  const parts = partsOf(value, zone);
  if (!parts) return fallback;
  return parts.hour == null ? dayText(parts) : `${dayText(parts)}, ${timeText(parts)}`;
}

// The viewer's own zone at that moment, e.g. "IST".
export function zoneAbbreviation(moment) {
  return new Intl.DateTimeFormat(undefined, { timeZoneName: 'short' }).formatToParts(new Date(moment))
    .find(part => part.type === 'timeZoneName').value;
}

export function formatDayTimeWithZone(moment) {
  return `${formatDayTime(new Date(moment).toISOString())} ${zoneAbbreviation(moment)}`;
}

export function dateKey(value, zone) {
  if (!value) return '';
  const local = LOCAL_VALUE.exec(String(value).trim());
  if (local) return `${local[1]}-${local[2]}-${local[3]}`;
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  try {
    const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {
      timeZone: zone || undefined, year: 'numeric', month: '2-digit', day: '2-digit',
    }).formatToParts(date).map(part => [part.type, part.value]));
    return `${parts.year}-${parts.month}-${parts.day}`;
  } catch {
    return '';
  }
}

const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;
const DATE_AND_TIME = /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/;
const TIME_ONLY = /^\d{2}:\d{2}(:\d{2})?$/;

export function friendlyDateText(text) {
  if (typeof text !== 'string') return text;
  const value = text.trim();
  if (DATE_ONLY.test(value)) return formatDay(value);
  if (DATE_AND_TIME.test(value) && !/(Z|[+-]\d{2}:?\d{2})$/.test(value)) return formatDayTime(value);
  if (TIME_ONLY.test(value)) return formatTime(`2000-01-01T${value}`);
  return text;
}

// An opening interval of a day or more means the place is always open.
export const isAllDay = (opensAt, closesAt) => new Date(closesAt) - new Date(opensAt) >= DAY_MS;
