// Convert explicit local wall times without guessing at daylight-saving overlaps or gaps.
export function localDateTime(value, zone) {
  if (!value || !zone) return '';
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA',
    { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit',
    hourCycle: 'h23' }).formatToParts(new Date(value)).map(part => [part.type, part.value]));
  return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}:${parts.second}` +
    `.${String(new Date(value).getUTCMilliseconds()).padStart(3, '0')}`;
}
export function localInstant(value, zone) {
  if (!zone) throw new Error('Confirm the timezone for your entered departure date and time.');
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,3})?)?$/.test(value)) throw new Error('Enter a valid local date and time.');
  try { new Intl.DateTimeFormat('en',
    { timeZone: zone }).format(); } catch { throw new Error('Enter a valid IANA timezone, in the form Area/City.'); }
  const wall = new Date(`${value}Z`);
  if (!Number.isFinite(wall.getTime())) throw new Error('Enter a valid local date and time.');
  const offsets = new Set();
  for (let hour = -36; hour <= 36; hour++) {
    const probe = new Date(wall.getTime() + hour * 3600000);
    offsets.add(new Date(`${localDateTime(probe, zone)}Z`).getTime() - probe.getTime());
  }
  const [date, clock] = value.split('T');
  const [hours, minutes, seconds = '00'] = clock.split(':');
  const [wholeSeconds, fraction = ''] = seconds.split('.');
  const normalized = `${date}T${hours}:${minutes}:${wholeSeconds}.${fraction.padEnd(3, '0')}`;
  if (wall.toISOString().slice(0, -1) !== normalized) throw new Error('This local date/time does not exist.');
  const matches = [...offsets].map(offset => new Date(wall.getTime() - offset)).filter(date => localDateTime(date, zone) === normalized);
  if (matches.length !== 1) throw new Error(matches.length
    ? 'This local time occurs twice during a daylight-saving change. Choose an unambiguous time; EXPLORE will not guess an offset.'
    : 'This local date/time does not exist in the selected timezone.');
  return matches[0].toISOString();
}
