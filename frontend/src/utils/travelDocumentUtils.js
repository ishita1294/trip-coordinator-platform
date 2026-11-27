import { formatDay, formatDayTime, formatTime } from './dateFormat.js';

export function formatTimestamp(value) {
  return formatDayTime(value, { fallback: 'Unknown date' });
}

export function formatInBookingZone(value, zone) {
  return formatDayTime(value, { zone, fallback: 'Unknown date' });
}

export function needsStatusClarification(lifecycle) {
  if (!lifecycle) return false;
  const settled = ['ACTIVE', 'CANCELLED', 'SUPERSEDED'].includes(lifecycle.value);
  return !(lifecycle.status === 'CLEAR' && settled);
}

export function readingBanner(processingStatus) {
  if (['UPLOADED', 'QUEUED', 'PROCESSING'].includes(processingStatus)) return null;
  return processingStatus === 'REVIEW_REQUIRED' ? 'Ready to review' : '';
}

export function endingConfirmationText(source, developer = false) {
  const words = {
    USER_CONFIRMED_SAME_AS_MEETING: 'You confirmed it ends where it starts (the meeting point)',
    USER_CONFIRMED_PLACE_ID: 'You picked the place on the map',
    USER_CONFIRMED: 'You confirmed this ending place',
    UNKNOWN: 'Not confirmed yet',
  };
  return words[source] || (developer ? source : 'Confirmed');
}

export function statusForAnswer(stillOn) {
  return stillOn ? 'ACTIVE' : 'CANCELLED';
}

export function answerForStatus(state) {
  if (state === 'ACTIVE') return true;
  return state === 'CANCELLED' ? false : null;
}

export const segmentFields = [
  ['segmentOrder', 'Segment order'],
  ['flightNumber', 'Flight number'],
  ['departureAirportCode', 'Departure airport'],
  ['departureDate', 'Departure date'],
  ['departureTime', 'Departure time'],
  ['arrivalAirportCode', 'Arrival airport'],
  ['arrivalDate', 'Arrival date'],
  ['arrivalTime', 'Arrival time'],
];

function isPresent(value) {
  return value != null && (typeof value !== 'string' || value.trim() !== '');
}

export function isComplete(proposal) {
  return proposal.length > 0 && proposal.every((group) =>
    isPresent(group.confirmationNumber) && isPresent(group.confirmationNumberType)
    && group.segments.length > 0 && group.segments.every((segment) =>
      segmentFields.every(([key]) => isPresent(segment[key]))));
}

export function isHistorical(proposal) {
  const now = new Date();
  const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
  return proposal.some((group) => {
    const latestArrivalDate = group.segments.reduce((latest, segment) =>
      segment.arrivalDate != null && (latest == null || segment.arrivalDate > latest)
        ? segment.arrivalDate : latest, null);
    return latestArrivalDate != null && latestArrivalDate < today;
  });
}

export function displayValue(key, value) {
  if (!isPresent(value)) return 'Not extracted';
  if (key.endsWith('Date') && /^\d{4}-\d{2}-\d{2}$/.test(value)) {
    return formatDay(value);
  }
  if (key.endsWith('Time') && /^\d{2}:\d{2}(:\d{2})?$/.test(value)) {
    return formatTime(`2000-01-01T${value}`);
  }
  return value;
}

export function isAttractionTour(documentType) {
  return documentType === 'ATTRACTION_TICKET' || documentType === 'TOUR_BOOKING';
}

export function isCompleteAttractionTour(proposal) {
  return proposal.length > 0 && proposal.every((booking) =>
    isPresent(booking.name) && isPresent(booking.startDate) && isPresent(booking.startTime));
}
