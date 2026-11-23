import { useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { readResponse } from '../api/travelDocumentsApi.js';

/** The error code the server sends when selected bookings fall outside the trip's dates. */
export const TRIP_DATES_CODE = 'TRIP_DATES_DO_NOT_COVER_BOOKINGS';
const MOST_LISTED = 5;

function words(isoDate) {
  const parts = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' })
    .formatToParts(new Date(`${isoDate}T00:00:00Z`));
  const part = type => parts.find(p => p.type === type)?.value;
  return { weekday: part('weekday'), day: part('day'), month: part('month'), year: part('year') };
}

export function readableDate(isoDate, yearToOmit) {
  const w = words(isoDate);
  const base = `${w.weekday} ${w.day} ${w.month}`;
  return yearToOmit === w.year ? base : `${base} ${w.year}`;
}

export function readableRange(start, end, yearToOmit) {
  const [from, to] = [words(start), words(end)];
  if (from.month !== to.month || from.year !== to.year) return `${readableDate(start, yearToOmit)} – ${readableDate(end, yearToOmit)}`;
  const tail = yearToOmit === to.year ? to.month : `${to.month} ${to.year}`;
  return `${from.weekday} ${from.day} – ${to.weekday} ${to.day} ${tail}`;
}

function pick(a, b, later) {
  return (a < b) === later ? b : a;
}

export function summaryLine(problem, yearToOmit) {
  const count = problem.outsideBookings?.length ?? 0;
  const noun = count === 1 ? '1 booking is' : `${count} bookings are`;
  return `${noun} outside your trip dates (${readableRange(problem.tripStart, problem.tripEnd, yearToOmit)}):`;
}

export default function TripDatesExtension({ problem, tripId, isOwner, onExtended, onTripChanged }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const yearToOmit = problem.tripStart.slice(0, 4);
  const outside = problem.outsideBookings || [];
  const range = readableRange(problem.requiredStart, problem.requiredEnd, yearToOmit);

  async function extend() {
    setBusy(true);
    setError('');
    try {
      const trip = await readResponse(await apiFetch(`/api/trips/${tripId}`), 'Unable to load the trip.');
      await readResponse(await apiFetch(`/api/trips/${tripId}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          name: trip.name,
          tripType: trip.tripType,
          startDate: pick(trip.startDate, problem.requiredStart, false),
          endDate: pick(trip.endDate, problem.requiredEnd, true),
        }),
      }), 'Unable to extend the trip.');
      onTripChanged?.();
      await onExtended();
    } catch (failure) {
      setError(failure.message || 'Unable to extend the trip.');
    } finally {
      setBusy(false);
    }
  }

  return <div className="explore-notice" role="status">
    <p>{summaryLine(problem, yearToOmit)}</p>
    <ul>
      {outside.slice(0, MOST_LISTED).map((booking, index) =>
        <li key={`${booking.name}-${booking.date}-${index}`}>{booking.name} — {readableDate(booking.date, yearToOmit)}</li>)}
    </ul>
    {outside.length > MOST_LISTED && <p>and {outside.length - MOST_LISTED} more</p>}
    <p>You can extend your trip to {range}, confirm only the bookings that fit, or upload this document to the right trip.</p>
    {isOwner
      ? <button type="button" disabled={busy} onClick={extend}>{busy ? 'Extending…' : `Extend trip to ${range}`}</button>
      : <p>Ask the trip owner to extend the trip.</p>}
    {error && <p className="status-message error" role="alert">{error}</p>}
  </div>;
}
