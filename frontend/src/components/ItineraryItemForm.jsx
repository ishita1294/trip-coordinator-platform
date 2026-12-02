import { useEffect, useState } from 'react';
import { formatDay } from '../utils/dateFormat.js';
import { isValidZone } from '../utils/timeZones.js';

const FLEXIBILITY_CHOICES = [
  ['FLEXIBLE', 'Flexible - can move to another time'],
  ['TIME_CONSTRAINED', 'Timing restrictions - for example opening hours'],
  ['FIXED', 'Fixed - should not move'],
];

const clockOf = value => (value && value.includes('T') ? value.slice(11, 16) : '');
const dayOf = value => (value ? value.slice(0, 10) : '');

const joinLocal = (date, clock) => (date && clock ? `${date}T${clock}:00` : null);

export default function ItineraryItemForm({
  trip, item, preset, placeName = '', suggestedZone = '', busy, error, onSave, onCancel,
}) {
  const editing = Boolean(item);
  const [title, setTitle] = useState(item?.title || '');
  const [date, setDate] = useState(dayOf(item?.startDateTime) || preset?.date || trip.startDate || '');
  const [start, setStart] = useState(clockOf(item?.startDateTime) || preset?.start || '');
  const [end, setEnd] = useState(clockOf(item?.endDateTime) || preset?.end || '');
  const [flexibility, setFlexibility] = useState(item?.flexibility || 'FLEXIBLE');
  const [zone, setZone] = useState(item?.timeZone || '');
  const [zoneTouched, setZoneTouched] = useState(false);
  const [problem, setProblem] = useState('');
  // The suggestion may arrive a moment after the form opens. It only fills an empty zone the traveller has not touched:
  // a new item, or an old item that never had a zone. A zone that is already saved is never replaced.
  useEffect(() => {
    if (!item?.timeZone && !zoneTouched && suggestedZone) setZone(suggestedZone);
  }, [suggestedZone]);

  function submit(event) {
    event.preventDefault();
    const found = checkFields({ title, date, start, end, trip, zone });
    setProblem(found);
    if (found) return;
    onSave({ title, startDateTime: joinLocal(date, start), endDateTime: joinLocal(date, end), flexibility, timeZone: zone.trim() });
  }

  return (
    <div className="modal-backdrop" role="presentation" onClick={onCancel}>
      <section className="detail-modal" role="dialog" aria-modal="true" aria-labelledby="item-form-title"
               onClick={event => event.stopPropagation()}>
        <h2 id="item-form-title">{editing ? 'Edit item' : 'Add to itinerary'}</h2>
        <form className="item-form" onSubmit={submit} noValidate>
          <label>What <input value={title} maxLength={255} autoComplete="off" onChange={event => setTitle(event.target.value)} /></label>
          {editing && placeName && (
            <p className="explore-muted">{`Shown as ${placeName} (Google Maps). Type a name to rename it.`}</p>
          )}
          <label>Day
            <input type="date" value={date} min={trip.startDate} max={trip.endDate} onChange={event => setDate(event.target.value)} />
          </label>
          <label>Starts <input type="time" value={start} onChange={event => setStart(event.target.value)} /></label>
          <label>Ends (optional) <input type="time" value={end} onChange={event => setEnd(event.target.value)} /></label>
          <label>Time zone (optional)
            <input value={zone} placeholder="e.g. Area/City" autoComplete="off"
                   onChange={event => { setZoneTouched(true); setZone(event.target.value); }} />
          </label>
          {!editing && (
            <label>Timing
              <select value={flexibility} onChange={event => setFlexibility(event.target.value)}>
                {FLEXIBILITY_CHOICES.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
              </select>
            </label>
          )}
          {(problem || error) && <p className="status-message error" role="alert">{problem || error}</p>}
          <div className="detail-actions">
            <button type="submit" disabled={busy}>{busy ? 'Saving…' : editing ? 'Save changes' : 'Add to itinerary'}</button>
            <button type="button" onClick={onCancel} disabled={busy}>Cancel</button>
          </div>
        </form>
      </section>
    </div>
  );
}

export function checkFields({ title, date, start, end, trip, zone = '' }) {
  if (!title.trim()) return 'Give the item a name.';
  if (!date) return 'Choose a day.';
  if (trip.startDate && (date < trip.startDate || date > trip.endDate)) {
    return `Choose a day inside your trip (${formatDay(trip.startDate)} – ${formatDay(trip.endDate)}).`;
  }
  if (!start) return 'Choose a start time.';
  if (end && end <= start) return 'The end time has to be after the start time.';
  if (zone.trim() && !isValidZone(zone)) return 'Time zone must be a zone name in the form Area/City, or left empty.';
  return '';
}
