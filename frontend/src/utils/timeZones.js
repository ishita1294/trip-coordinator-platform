/**
 * Helpers that make time zones readable. A time zone is stored as an IANA name such as "Asia/Kolkata"; people
 * think in cities and in "GMT+5:30", so these helpers turn one into the other.
 */

/** The city part of an IANA zone name, e.g. "Asia/Kolkata" -> "Kolkata", "America/Argentina/Buenos_Aires" -> "Buenos Aires". */
export function zoneCity(zone) {
  if (!zone) return '';
  if (zone === 'UTC') return 'UTC';
  return String(zone).split('/').pop().replaceAll('_', ' ');
}

/** True when the browser knows this zone name. */
export function isValidZone(zone) {
  if (typeof zone !== 'string' || !zone.trim()) return false;
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone.trim() }).format();
    return true;
  } catch {
    return false;
  }
}

/** The zone's offset from Greenwich on the given date, written like "GMT+5:30"; '' when it cannot be worked out. */
export function zoneOffset(zone, date = new Date()) {
  try {
    const part = new Intl.DateTimeFormat('en', { timeZone: zone, timeZoneName: 'shortOffset' })
      .formatToParts(date).find(item => item.type === 'timeZoneName');
    return part ? part.value : '';
  } catch {
    return '';
  }
}

/** One line for a day heading or a picker: the city and its offset, e.g. "Singapore (GMT+8)". */
export function zoneLabel(zone, date) {
  if (!zone) return '';
  const offset = zoneOffset(zone, date);
  return offset ? `${zoneCity(zone)} (${offset})` : zoneCity(zone);
}

/**
 * The zone in plain words with its offset, for example "India time (GMT+5:30)". This names the region the clock
 * belongs to, not a city, so it is safe to show when the real city is not known.
 */
export function zoneTimeLabel(zone, date = new Date()) {
  if (!zone) return '';
  let name = '';
  try {
    name = new Intl.DateTimeFormat('en', { timeZone: zone, timeZoneName: 'longGeneric' })
      .formatToParts(date).find(part => part.type === 'timeZoneName')?.value || '';
  } catch {
    name = '';
  }
  const words = name.replace(/ Standard Time$/, ' time').replace(/ Time$/, ' time');
  const offset = zoneOffset(zone, date);
  return [words, offset && `(${offset})`].filter(Boolean).join(' ');
}

/** Some browsers list an old spelling of a city (Asia/Calcutta); travellers search for the modern one (Kolkata). */
const MODERN_SPELLINGS = {
  'Asia/Calcutta': 'Asia/Kolkata', 'Asia/Katmandu': 'Asia/Kathmandu', 'Asia/Saigon': 'Asia/Ho_Chi_Minh',
  'Asia/Rangoon': 'Asia/Yangon', 'Europe/Kiev': 'Europe/Kyiv',
};

/** Every zone the browser knows (always including UTC), as { value, label } sorted by city for a searchable list. */
export function zoneChoices(date = new Date()) {
  const known = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : [];
  const names = new Set(['UTC']);
  for (const name of known) names.add(isValidZone(MODERN_SPELLINGS[name]) ? MODERN_SPELLINGS[name] : name);
  return [...names]
    .map(value => ({ value, label: `${zoneLabel(value, date)} · ${value}` }))
    .sort((first, second) => zoneCity(first.value).localeCompare(zoneCity(second.value)));
}

/** Keeps the choices whose city, region or offset contains every word typed (ignoring capitals). */
export function filterZoneChoices(choices, query) {
  const words = String(query || '').toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return choices;
  return choices.filter(choice => words.every(word => choice.label.toLowerCase().includes(word)));
}
