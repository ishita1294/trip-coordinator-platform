const LONGEST_QUERY = 160;

export function meetingSearchText(commitment, location) {
  const confirmed = commitment?.meetingPlaceName && commitment?.meetingPlaceCity
    ? [commitment.meetingPlaceName, commitment.meetingPlaceCity]
    : [location?.name, location?.address];
  return confirmed.filter(Boolean).join(', ').slice(0, LONGEST_QUERY);
}

export function venueSearchText(location) {
  return [location?.name, location?.address].filter(Boolean).join(', ').slice(0, LONGEST_QUERY);
}
