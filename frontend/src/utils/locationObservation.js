export const freshObservation = location =>
  Boolean(
    location?.coordinates &&
      Number.isFinite(location.coordinates.latitude) &&
      Number.isFinite(location.coordinates.longitude) &&
      Number.isFinite(Date.parse(location.observedAt)) &&
      Date.parse(location.observedAt) >= Date.now() - 300000 &&
      Date.parse(location.observedAt) <= Date.now() + 60000 &&
      (location.accuracyMeters == null || location.accuracyMeters <= 500) &&
      (location.source === 'SELECTED' || (location.source === 'DEVICE' && location.accuracyMeters != null))
  );

export const bookingEndpointChoice = booking =>
  ({
    USER_CONFIRMED_SAME_AS_MEETING: 'SAME_AS_MEETING_POINT',
    UNKNOWN: 'UNKNOWN',
    USER_CONFIRMED: 'LOCATION',
    USER_CONFIRMED_PLACE_ID: 'LOCATION',
  })[booking?.endingLocationSource] || null;

export const selectedObservation = () => ({
  source: 'SELECTED',
  observedAt: new Date().toISOString(),
  accuracyMeters: null,
});
