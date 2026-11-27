/** Whole minutes from seconds, so the screen says "3 min", never "3.2 min". */
export const wholeMinutes = seconds => Math.round(seconds / 60);

function timeThere(minutes) {
  const size = Math.abs(minutes);
  if (!size) return null;
  return `${size} ${minutes > 0 ? 'more' : 'fewer'} ${size === 1 ? 'minute' : 'minutes'}`;
}

function travelTime(minutes) {
  const size = Math.abs(minutes);
  if (!size) return null;
  return `${size} ${size === 1 ? 'minute' : 'minutes'} ${minutes > 0 ? 'more' : 'less'} travel`;
}

/**
 * One plain sentence comparing the second place with the first, from the server's signed differences:
 * "Cafe Bonjour gives you 4 more minutes there and 3 minutes less travel." Time there is left out when the search has none
 * (open-ended). `travelChange` is the change in whole minutes worked out from the rounded totals shown in the table, so the sentence
 * matches them; without it the server's difference is rounded instead. Returns null when nothing is known.
 */
export function comparisonSentence(name, difference, openEnded = false, travelChange) {
  if (!name || !difference) return null;
  const parts = [];
  const there = difference.visitingMinutesChange;
  if (!openEnded && there != null) parts.push(timeThere(there) ? `${timeThere(there)} there` : 'the same time there');
  const travel = travelChange !== undefined ? travelChange : difference.totalTravelSecondsChange == null ? null
    : wholeMinutes(difference.totalTravelSecondsChange);
  if (travel != null) parts.push(travelTime(travel) || 'about the same travel');
  return parts.length ? `${name} gives you ${parts.join(' and ')}.` : null;
}

export function whatIfSentence(name, now, before, difference, openEnded = false) {
  if (!now) return `${name}: this change could not be checked.`;
  const pieces = [];
  if (!openEnded && now.availableVisitMinutes != null) {
    const gap = difference?.visitingMinutesChange;
    const note = gap == null ? '' : gap === 0 ? ' (no change)' : ` (${Math.abs(gap)} ${gap > 0 ? 'more' : 'less'})`;
    pieces.push(`${now.availableVisitMinutes} min there${note}`);
  }
  const travel = difference?.totalTravelSecondsChange;
  const travelGap = travel == null ? null : wholeMinutes(travel);
  pieces.push(travelGap == null ? 'travel not compared' : travelGap === 0 ? 'travel about the same'
    : `travel ${Math.abs(travelGap)} min ${travelGap > 0 ? 'more' : 'less'}`);
  return `${name}: ${pieces.join(', ')}.`;
}
