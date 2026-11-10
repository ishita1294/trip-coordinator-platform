import { formatDay, formatTime, formatDayTime } from './dateFormat.js';

/**
 * Itinerary dates and times as the traveller reads them. These are thin wrappers over the shared formatter so the
 * itinerary looks the same as every other screen; itinerary values are local (no zone) and are never shifted.
 */
const NOT_SCHEDULED = { fallback: 'Not scheduled' };

/** The day of an itinerary value, e.g. "Thu 12 Nov". The second argument is kept for older callers and is ignored. */
export function formatScheduleDate(value) {
  return formatDay(value, NOT_SCHEDULED);
}

/** The clock time of an itinerary value, e.g. "9:00 AM". */
export function formatScheduleTime(value) {
  return formatTime(value, NOT_SCHEDULED);
}

/** Day and time of an itinerary value, e.g. "Thu 12 Nov, 9:00 AM". */
export function formatScheduleDateTime(value) {
  return formatDayTime(value, NOT_SCHEDULED);
}

/** What each kind of clash the server can report means in everyday words. */
const CONFLICT_TYPE_WORDS = { MEMBER_OVERLAP: 'Overlaps in time' };

/** A clash type in plain words. A type we do not know yet still reads kindly instead of showing a raw code. */
export function conflictTypeLabel(type) {
  return CONFLICT_TYPE_WORDS[type] || 'Clashes with another item';
}

export const schedulingFlexibility = {
  FLEXIBLE: { label: 'Flexible plan', description: 'Can usually move to another suitable time.' },
  TIME_CONSTRAINED: { label: 'Timing restrictions', description: 'Can move only within known timing restrictions, such as opening hours.' },
  FIXED: { label: 'Fixed time', description: 'Should not be moved unless the reservation or provider allows a change.' },
};
