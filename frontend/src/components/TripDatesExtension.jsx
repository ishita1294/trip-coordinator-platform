import { useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { readResponse } from '../api/travelDocumentsApi.js';

/** The error code the server sends when selected bookings fall outside the trip's dates. */
export const TRIP_DATES_CODE = 'TRIP_DATES_DO_NOT_COVER_BOOKINGS';
const MOST_LISTED = 5;

/** Splits an ISO date into the weekday, day, month and year words used on screen, e.g. Tue / 27 / Oct / 2026. */
function words(isoDate) {
  const parts = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' })
    .formatToParts(new Date(`${isoDate}T00:00:00Z`));
  const part = type => parts.find(p => p.type === type)?.value;
  return { weekday: part('weekday'), day: part('day'), month: part('month'), year: part('year') };
}

/**
 * Writes a calendar date the way travellers read it, for example "Tue 27 Oct". The year is added only when it differs
 * from `yearToOmit`, so dates in the trip's own year stay short.
 */
export function readableDate(isoDate, yearToOmit) {
  const w = words(isoDate);
  const base = `${w.weekday} ${w.day} ${w.month}`;
  return yearToOmit === w.year ? base : `${base} ${w.year}`;
}

/** Writes a date range such as "Wed 4 – Tue 10 Nov"; the month (and year) is written once when both ends share it. */
export function readableRange(start, end, yearToOmit) {
  const [from, to] = [words(start), words(end)];
  if (from.month !== to.month || from.year !== to.year) return `${readableDate(start, yearToOmit)} – ${readableDate(end, yearToOmit)}`;
  const tail = yearToOmit === to.year ? to.month : `${to.month} ${to.year}`;
  return `${from.weekday} ${from.day} – ${to.weekday} ${to.day} ${tail}`;
}

/** Takes the earlier of two ISO dates (or the later, when `later` is true); ISO dates sort correctly as text. */
function pick(a, b, later) {
  return (a < b) === later ? b : a;
}

/** The first line of the notice, e.g. "4 bookings are outside your trip dates (Wed 4 – Tue 10 Nov):". */
export function summaryLine(problem, yearToOmit) {
  const count = problem.outsideBookings?.length ?? 0;
  const noun = count === 1 ? '1 booking is' : `${count} bookings are`;
  return `${noun} outside your trip dates (${readableRange(problem.tripStart, problem.tripEnd, yearToOmit)}):`;
}

/**
 * Shown when bookings are outside the trip's dates. This is a choice rather than an error, so it uses the amber notice style.
 * It is built from the structured fields in the server's reply (never by reading the sentence): a summary line, a short list of
 * the bookings, the options, and for the trip owner a button that widens the trip to cover everything and tries again.
 * Anyone else is told to ask the trip owner. `onTripChanged` lets the app reload the trip so the new dates show everywhere.
 */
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
