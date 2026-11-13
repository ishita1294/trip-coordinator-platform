import { useMemo, useState } from 'react';
import { filterZoneChoices, isValidZone, zoneChoices, zoneLabel } from '../utils/timeZones.js';

/** How many matching zones are listed at once, so the list stays short and quick to scan. */
const MOST_SHOWN = 40;

/**
 * Lets a traveller pick a time zone by typing a city instead of an IANA name. Typing narrows the list; choosing
 * a row sets the zone. A zone that is already set but not in the list (an unusual old value) is kept and shown.
 * It reports the chosen IANA name through onChange and never lets a made-up name through.
 */
export default function TimeZonePicker({ value, onChange, label = 'Time zone', disabled = false }) {
  const [query, setQuery] = useState('');
  const all = useMemo(() => zoneChoices(), []);
  const matches = useMemo(() => filterZoneChoices(all, query).slice(0, MOST_SHOWN), [all, query]);
  // The zone already chosen always stays in the list, even when the search no longer matches it.
  const chosen = value && !matches.some(choice => choice.value === value)
    ? [all.find(choice => choice.value === value) || (isValidZone(value) ? { value, label: `${zoneLabel(value)} · ${value}` } : null)]
    : [];
  const options = [...chosen.filter(Boolean), ...matches];
  return (
    <div className="timezone-picker">
      <label>{label}
        <select aria-label={label} value={value || ''} disabled={disabled} onChange={event => onChange(event.target.value)}>
          <option value="">Choose a city…</option>
          {options.map(choice => <option key={choice.value} value={choice.value}>{choice.label}</option>)}
        </select>
      </label>
      <label>Search by city
        <input type="search" value={query} disabled={disabled} autoComplete="off" placeholder="e.g. Singapore"
               onChange={event => setQuery(event.target.value)} />
      </label>
    </div>
  );
}
