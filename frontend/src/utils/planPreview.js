import { dateKey, formatDayTime, formatTime } from './dateFormat.js';
import { roundUpToFive } from './visitTimes.js';

export const USUAL_HOURS_NOTE = 'Based on usual opening hours - check closer to the date.';

/**
 * What the preview lets the traveller do. Real blockers (reasons, status REVIEW_REQUIRED) stop the plan. Check-before-you-go notes
 * (a visit's warnings) never block: the plan can still be added with "Add anyway", and the notes are saved on the itinerary items.
 * When the only note is the usual-hours one (the visit's usualHours flag), the normal Add button shows with that note beneath it.
 */
export function planAction(preview) {
  if (!preview || preview.status !== 'READY') return 'blocked';
  return preview.visits.some(v => (v.warnings || []).length > (v.usualHours ? 1 : 0)) ? 'anyway' : 'ready';
}

export const clock = (instant, zone) => formatDayTime(instant, { zone });

/** A moment shown rounded up to the next 5 minutes ("11:05"), so the plan reads cleanly; exact times live under Details. */
export const fiveMinuteClock = (instant, zone) => formatDayTime(new Date(roundUpToFive(Date.parse(instant))).toISOString(), { zone });

export function suggestionText(suggested, visitStart, zone) {
  return dateKey(suggested, zone) === dateKey(visitStart, zone) ? formatTime(suggested, { zone }) : formatDayTime(suggested, { zone });
}

export const routeMinutes = route => route?.departureAt && route?.arrivalAt
  ? Math.round((Date.parse(route.arrivalAt) - Date.parse(route.departureAt)) / 60000) : null;

export function durationText(totalMinutes) {
  const minutes = Math.max(0, Math.floor(totalMinutes));
  const hours = Math.floor(minutes / 60), rest = minutes % 60;
  if (hours === 0) return `${rest} min`;
  return rest === 0 ? `${hours} h` : `${hours} h ${rest} min`;
}

export function minutesPhrase(totalMinutes) {
  if (Math.floor(totalMinutes) > 60) return durationText(totalMinutes);
  const whole = Math.max(0, Math.floor(totalMinutes));
  return `${whole} ${whole === 1 ? 'minute' : 'minutes'}`;
}

export function aboutTravel(minutes) {
  return minutes < 1 ? 'Less than a minute' : `About ${minutesPhrase(minutes)}`;
}

export function checksLabel(count) {
  return `${count} ${count === 1 ? 'check' : 'checks'}`;
}

export const NO_TRANSIT_TIMETABLE = "Public transport timetables aren't available for this date yet. "
  + 'Try walking or check again closer to the trip.';

/**
 * True when the search used public transport and most places came back with no route at all (the timetables do not reach that far
 * ahead). Why: one plain line above the results explains it, instead of every card saying "Travel time not verified". Nothing is guessed.
 */
export function transitTimetablesMissing(mode, candidates) {
  const list = (candidates || []).filter(Boolean);
  if (mode !== 'TRANSIT' || list.length === 0) return false;
  return list.filter(candidate => !candidate.outbound).length * 2 > list.length;
}
