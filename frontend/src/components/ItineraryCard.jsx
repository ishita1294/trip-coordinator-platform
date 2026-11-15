import { formatScheduleDate, formatScheduleTime, schedulingFlexibility } from '../utils/itineraryFormatting.js';
import { arrivalLine, cleanTitle } from '../utils/itineraryDays.js';

/**
 * One booking or planned item in the day list. It shows the time range, the title (without document labels such
 * as "(REPLACEMENT)"), and - when the booking says so - when to be there and where to meet, for example
 * "Pickup 5:00 AM, Hotel lobby". A "Clash" tag appears only when the item overlaps another one.
 */
function ItineraryCard({ item, hasOpenConflict, isSelected, isHighlighted, onClick }) {
  const timing = schedulingFlexibility[item.flexibility];
  const spansDates = item.endDateTime && item.startDateTime?.split('T')[0] !== item.endDateTime.split('T')[0];
  const arrival = arrivalLine(item);
  const location = arrival || item.reservation?.structuredLocation?.name || item.reservation?.location
    || item.activity?.destination?.name;

  return (
    <button
      type="button"
      className={`itinerary-item ${isSelected ? 'is-selected' : ''} ${isHighlighted ? 'is-overlap-highlight' : ''}`}
      onClick={onClick}
    >
      <span className="item-icon" aria-hidden="true">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6">
          <circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" />
        </svg>
      </span>
      <span className="time-block">
        <span>{formatScheduleTime(item.startDateTime)}</span>
        <span>{item.endDateTime
          ? `– ${spansDates ? `${formatScheduleDate(item.endDateTime)} · ` : ''}${formatScheduleTime(item.endDateTime)}`
          : 'End not planned'}</span>
      </span>
      <span className="item-details">
        <span className="item-title">{cleanTitle(item.title)}</span>
        {location && <span className={arrival ? 'item-location item-arrival' : 'item-location'}>{location}</span>}
      </span>
      <span className="item-tags">
        {timing && <span className={`timing-badge timing-${item.flexibility.toLowerCase()}`}
          title={`${timing.description}${!item.endDateTime ? ' Only a start is scheduled; the end is not planned.' : ''}`}>{timing.label}</span>}
        {hasOpenConflict && <span className="conflict-badge">Clash</span>}
      </span>
      <span className="item-chevron" aria-hidden="true">›</span>
    </button>
  );
}

export default ItineraryCard;
