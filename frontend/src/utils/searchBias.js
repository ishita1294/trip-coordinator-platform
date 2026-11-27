/**
 * Chooses the point a starting-place search should lean towards, using only facts about the trip, never where the device is.
 * In order: the previous booking's position, the suggested start, the next booking's position, the next booking's destination,
 * then a starting place already confirmed on this trip. Returns null when none is known, and the search then leans nowhere.
 */
export function searchBiasPoint({ opportunity, contextualDestination, earlierStart }) {
  return (
    (!opportunity?.before?.flight && opportunity?.before?.coordinates) ||
    opportunity?.suggestedOrigin ||
    opportunity?.after?.coordinates ||
    contextualDestination ||
    earlierStart ||
    null
  );
}

export const NO_BIAS_HINT = "Include the city in your search, e.g. 'park name, city'.";
