import { formatScheduleDate, formatScheduleTime, schedulingFlexibility } from '../utils/itineraryFormatting.js';
import { arrivalLine } from '../utils/itineraryDays.js';
import PlaceTitle from './PlaceTitle.jsx';

function ItineraryCard({ item, placeName, namesLoading, dayCity, memberCount, currentMemberId, hasOpenConflict, warning, isSelected, isHighlighted, onClick }) {
  const timing = schedulingFlexibility[item.flexibility];
  const spansDates = item.endDateTime && item.startDateTime?.split('T')[0] !== item.endDateTime.split('T')[0];
  const arrival = arrivalLine(item);
  const destination = item.activity?.destination?.name;
  const location = arrival || item.reservation?.structuredLocation?.name || item.reservation?.location
    || (destination !== dayCity ? destination : '');

  const going = item.participants;
  const notGoing = memberCount && going && !going.some(person => person.memberId === currentMemberId);
  const extraGoing = going ? going.length - 2 : 0;
  const whoIsGoing = going && going.length !== memberCount
    && `${going.slice(0, 2).map(person => person.name).join(', ')}${extraGoing > 0 ? ` +${extraGoing}` : ''}`;

  return (
    <button
      type="button"
      className={`itinerary-item ${notGoing ? 'is-not-going' : ''} ${isSelected ? 'is-selected' : ''} ${isHighlighted ? 'is-overlap-highlight' : ''}`}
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
        <span className="item-title"><PlaceTitle item={item} placeName={placeName} loading={namesLoading} /></span>
        {location && <span className={arrival ? 'item-location item-arrival' : 'item-location'}>{location}</span>}
        {memberCount && whoIsGoing && <span className="item-location">Going: {whoIsGoing}</span>}
        {warning && <span className="item-location item-warning" role="status">{warning}</span>}
      </span>
      <span className="item-tags">
        {timing && <span className={`timing-badge timing-${item.flexibility.toLowerCase()}`}
          title={`${timing.description}${!item.endDateTime ? ' Only a start is scheduled; the end is not planned.' : ''}`}>{
            timing.label}</span>}
        {hasOpenConflict && <span className="conflict-badge">Clash</span>}
      </span>
      <span className="item-chevron" aria-hidden="true">›</span>
    </button>
  );
}

export default ItineraryCard;
