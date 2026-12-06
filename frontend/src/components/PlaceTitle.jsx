import { cleanTitle } from '../utils/itineraryDays.js';
import { STOP_LABEL, UNNAMED_STOP_LABEL } from '../utils/stopNames.js';

// An Explore stop is saved with a plain label; its real name is looked up live and may be missing.
export default function PlaceTitle({ item, placeName, loading }) {
  if (placeName) return placeName;
  if (item.title !== STOP_LABEL || !item.activity?.googlePlaceId) return cleanTitle(item.title);
  if (loading) return <span className="name-bar" role="status" aria-label="Loading place name" />;
  return <span className="muted-name">{UNNAMED_STOP_LABEL}</span>;
}
