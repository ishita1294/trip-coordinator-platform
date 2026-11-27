import { dayBounds } from './itineraryDays.js';
import { localInstant } from './exploreTime.js';

export const tripHoursZone = hours => (typeof hours?.timeZone === 'string' ? hours.timeZone : '');

/**
 * When an open-ended search (no deadline) should start: the chosen trip day at that day's exploration start, in the trip's time zone,
 * so opening hours are judged for that day. Returns null, meaning "now", when the trip day or zone is unknown or when that start has
 * already passed (a search never starts earlier than now). A minute of slack avoids sending a start that is already stale.
 */
export function openEndedDeparture({ tripDay, hours, now = Date.now() }) {
  const zone = tripHoursZone(hours);
  if (!tripDay || !zone) return null;
  try {
    const start = localInstant(dayBounds(tripDay, hours).start, zone);
    return Date.parse(start) > now + 60000 ? start : null;
  } catch {
    return null;
  }
}
