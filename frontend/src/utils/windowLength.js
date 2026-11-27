const SHORTEST_WINDOW_MINUTES = 15;

export function windowTooShort(item, minimum = SHORTEST_WINDOW_MINUTES) {
  const start = Date.parse(item?.earliestStart);
  const end = Date.parse(item?.latestEnd);
  return Number.isFinite(start) && Number.isFinite(end) && end - start < minimum * 60000;
}
