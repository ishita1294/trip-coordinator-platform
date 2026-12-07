import ItineraryCard from './ItineraryCard.jsx';
import { formatDay, formatTime, dateKey } from '../utils/dateFormat.js';
import { dayZoneNote, overlapWarning } from '../utils/itineraryDays.js';

function freeLabel(window) {
  const crossesMidnight = dateKey(window.localEarliestStart) !== dateKey(window.localLatestEnd);
  const endTime = formatTime(window.localLatestEnd);
  const end = crossesMidnight ? `${formatDay(window.localLatestEnd)}, ${endTime}` : endTime;
  return `Free ${formatTime(window.localEarliestStart)} – ${end}`;
}

function FreeTime({ window, onFindThingsToDo }) {
  return (
    <div className="itinerary-free">
      <span>{freeLabel(window)}</span>
      <button type="button" className="link-button" onClick={() => onFindThingsToDo(dateKey(window.localEarliestStart), window)}>
        Find things to do
      </button>
    </div>
  );
}

export default function ItineraryTimeline({
  days, placeNames = {}, namesLoading, conflictedItemIds, memberCount, currentMemberId, highlightedItemIds, selectedItemId, onSelectItem, onFindThingsToDo, onAddToDay,
}) {
  return days.map(day => {
    const itemCount = day.entries.filter(entry => entry.kind === 'item').length;
    const zoneNote = dayZoneNote(day);
    const dayItems = day.entries.filter(entry => entry.kind === 'item').map(entry => entry.item);
    return (
      <section className="itinerary-day" key={day.date || 'unscheduled'} aria-label={day.date ? formatDay(day.date) : 'Unscheduled'}>
        <div className="itinerary-day-heading">
          <h3>{day.date ? formatDay(day.date) : 'Unscheduled'}</h3>
          {zoneNote && <span className="itinerary-day-zone">{zoneNote}</span>}
          {itemCount > 0 && <span>{`${itemCount} ${itemCount === 1 ? 'item' : 'items'}`}</span>}
          {day.date && onAddToDay && (
            <button type="button" className="link-button" onClick={() => onAddToDay(day.date, null)}>Add to this day</button>
          )}
        </div>
        {itemCount === 0 ? (
          <div className="itinerary-day-empty">
            <p>Nothing planned yet</p>
            {day.date && onFindThingsToDo && (
              <button type="button" className="link-button" onClick={() => onFindThingsToDo(day.date, null)}>Find things to do</button>
            )}
          </div>
        ) : (
          <div className="itinerary-day-items">
            {day.entries.map(entry => entry.kind === 'free'
              ? <FreeTime key={`free-${entry.window.id || entry.at}`} window={entry.window} onFindThingsToDo={onFindThingsToDo} />
              : <ItineraryCard key={entry.item.id} item={entry.item} placeName={placeNames[entry.item.id]}
                  namesLoading={namesLoading} dayCity={day.city}
                  memberCount={memberCount} currentMemberId={currentMemberId}
                  hasOpenConflict={conflictedItemIds.has(entry.item.id)}
                  isSelected={selectedItemId === entry.item.id} isHighlighted={highlightedItemIds.has(entry.item.id)}
                  warning={overlapWarning(entry.item, dayItems)}
                  onClick={() => onSelectItem(entry.item)} />)}
          </div>
        )}
      </section>
    );
  });
}
