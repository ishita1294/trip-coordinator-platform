
export function zoneCity(zone) {
  if (!zone) return '';
  if (zone === 'UTC') return 'UTC';
  return String(zone).split('/').pop().replaceAll('_', ' ');
}

export function isValidZone(zone) {
  if (typeof zone !== 'string' || !zone.trim()) return false;
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone.trim() }).format();
    return true;
  } catch {
    return false;
  }
}

export function zoneOffset(zone, date = new Date()) {
  try {
    const part = new Intl.DateTimeFormat('en', { timeZone: zone, timeZoneName: 'shortOffset' })
      .formatToParts(date).find(item => item.type === 'timeZoneName');
    return part ? part.value : '';
  } catch {
    return '';
  }
}

export function zoneLabel(zone, date) {
  if (!zone) return '';
  const offset = zoneOffset(zone, date);
  return offset ? `${zoneCity(zone)} (${offset})` : zoneCity(zone);
}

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

const MODERN_SPELLINGS = {
  'Asia/Calcutta': 'Asia/Kolkata', 'Asia/Katmandu': 'Asia/Kathmandu', 'Asia/Saigon': 'Asia/Ho_Chi_Minh',
  'Asia/Rangoon': 'Asia/Yangon', 'Europe/Kiev': 'Europe/Kyiv',
};

export function zoneChoices(date = new Date()) {
  const known = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : [];
  const names = new Set(['UTC']);
  for (const name of known) names.add(isValidZone(MODERN_SPELLINGS[name]) ? MODERN_SPELLINGS[name] : name);
  return [...names]
    .map(value => ({ value, label: `${zoneLabel(value, date)} · ${value}` }))
    .sort((first, second) => zoneCity(first.value).localeCompare(zoneCity(second.value)));
}

export function filterZoneChoices(choices, query) {
  const words = String(query || '').toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) return choices;
  return choices.filter(choice => words.every(word => choice.label.toLowerCase().includes(word)));
}
