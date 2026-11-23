import { formatDay, formatTime, formatDayTime } from './dateFormat.js';

const NOT_SCHEDULED = { fallback: 'Not scheduled' };

export function formatScheduleDate(value) {
  return formatDay(value, NOT_SCHEDULED);
}

export function formatScheduleTime(value) {
  return formatTime(value, NOT_SCHEDULED);
}

export function formatScheduleDateTime(value) {
  return formatDayTime(value, NOT_SCHEDULED);
}

const CONFLICT_TYPE_WORDS = { MEMBER_OVERLAP: 'Overlaps in time' };

export function conflictTypeLabel(type) {
  return CONFLICT_TYPE_WORDS[type] || 'Clashes with another item';
}

export const schedulingFlexibility = {
  FLEXIBLE: { label: 'Flexible plan', description: 'Can usually move to another suitable time.' },
  TIME_CONSTRAINED: { label: 'Timing restrictions', description: 'Can move only within known timing restrictions, such as opening hours.' },
  FIXED: { label: 'Fixed time', description: 'Should not be moved unless the reservation or provider allows a change.' },
};
