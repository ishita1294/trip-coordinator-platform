import { durationText, minutesPhrase } from './planPreview';
import { formatTime } from './dateFormat.js';

function minutesLate(result) {
  const routes = result.routes || [];
  if (routes.length !== (result.restingLocationSelected ? 2 : 1)) return null;
  const late = (Date.parse(routes[routes.length - 1].arrivalAt) - Date.parse(result.requiredArrivalAt)) / 60000;
  return Number.isFinite(late) && late > 0 ? Math.ceil(late) : null;
}

function visitingPhrase(details) {
  const place = details?.placeName || 'this place';
  const minutes = details?.visitMinutes;
  return Number.isFinite(minutes) && minutes > 0 ? `visiting ${place} (about ${durationText(Math.round(minutes))})` : `visiting ${place}`;
}

/**
 * The answer to "can I rest before my next booking?" as a plain Yes or No with the reason and the numbers the server returned:
 * "No – visiting Boston Public Market (about 45 min) leaves no time to rest before 13:50." or "Yes – visiting ... leaves about
 * 40 minutes to rest before you need to leave at 13:10 for <booking>." `details` carries the place name, the visit length in minutes
 * and the booking's time zone, which the client already knows. When the trip would be late the reason says by how much. The travel
 * times are checked even when the place itself is not fully confirmed (for example unknown opening hours), so the answer is still
 * given, with a short note. "We couldn't check" is kept for a real failure, when no travel times came back.
 */
export function restSentence(result, nextName, restName, details = {}) {
  const booking = nextName || 'your next booking';
  const visiting = visitingPhrase(details);
  const use = result.restingLocationSelected ? 'to rest' : 'to spare';
  const arriveBy = result.requiredArrivalAt ? formatTime(result.requiredArrivalAt, { zone: details.zone, fallback: '' }) : '';
  const before = arriveBy ? ` before ${arriveBy}` : '';
  if (result.status === 'INFEASIBLE') {
    const late = minutesLate(result);
    return `No – ${visiting} leaves no time ${use}${before || ` before ${booking}`}${late ? ` (you'd arrive about ${durationText(late)} late)`
      : ''}.`;
  }
  const checked = (result.status === 'VERIFIED' || result.status === 'UNVERIFIED') && result.leaveRestBy && result.availableMinutes != null;
  if (!checked) return `We couldn't check this plan against ${booking}. Try again in a moment.`;
  if (!(result.availableMinutes > 0)) return `No – ${visiting} leaves no time ${use}${before || ` before ${booking}`}.`;
  const where = restName && result.restingLocationSelected ? ` at ${restName}` : '';
  const leave = formatTime(result.leaveRestBy, { zone: details.zone, fallback: '' });
  const note = result.status === 'UNVERIFIED' ? " The visit itself isn't fully confirmed (for example its opening hours)." : '';
  return `Yes – ${visiting} leaves about ${minutesPhrase(result.availableMinutes)} ${use}${where}`
    + `${leave ? ` before you need to leave at ${leave}` : ''} for ${booking}.${note}`;
}
