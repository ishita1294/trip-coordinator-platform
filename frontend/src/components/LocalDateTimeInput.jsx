import { useId } from 'react';

// Keep partial edits as wall-time text. Convert to an instant only on explicit submission.
export default function LocalDateTimeInput({ label, value, onChange, help }) {
  const id = useId();
  const [date = '', clock = ''] = value.split('T');
  const update = (nextDate, nextClock) => onChange(!nextDate && !nextClock ? '' : `${nextDate}T${nextClock}`);
  return <fieldset className="explore-local-time"><legend>{label}</legend><div className="explore-grid">
    <label className="explore-field" htmlFor={`${id}-date`}>Date<input id={`${id}-date`} type="date" value={date}
      onChange={event => update(event.target.value, clock)} /></label>
    <label className="explore-field" htmlFor={`${id}-time`}>Time<input id={`${id}-time`} type="time" step="60" value={clock}
      onChange={event => update(date, event.target.value)} /></label>
  </div>{help && <p className="explore-muted">{help}</p>}<button type="button" onClick={() => onChange('')}>Clear {label.toLowerCase()}</button></fieldset>;
}
