import ItineraryCard from './ItineraryCard.jsx';
import { formatDay, formatTime, dateKey } from '../utils/dateFormat.js';
import { dayZoneNote } from '../utils/itineraryDays.js';

/** "Free 11:00 AM – 6:15 PM", adding the day when the gap runs past midnight. */
function freeLabel(window) {
  const crossesMidnight = dateKey(window.localEarliestStart) !== dateKey(window.localLatestEnd);
  const endTime = formatTime(window.localLatestEnd);
  const end = crossesMidnight ? `${formatDay(window.localLatestEnd)}, ${endTime}` : endTime;
  return `Free ${formatTime(window.localEarliestStart)} – ${end}`;
}

/** One quiet line for a gap between bookings, with a link that opens Explore for that day. */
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

/**
 * The day-by-day schedule. Every trip day is listed: an empty day says "Nothing planned yet", a busy day lists its
 * bookings in time order with the free gaps between them, and each day heading shows the city and time zone when known.
 * It only displays; clicking, finding things to do and adding are handed back through the callbacks.
 */
export default function ItineraryTimeline({
  days, conflictedItemIds, highlightedItemIds, selectedItemId, onSelectItem, onFindThingsToDo, onAddToDay,
}) {
  return days.map(day => {
    const itemCount = day.entries.filter(entry => entry.kind === 'item').length;
    const zoneNote = dayZoneNote(day);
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
              : <ItineraryCard key={entry.item.id} item={entry.item} hasOpenConflict={conflictedItemIds.has(entry.item.id)}
                  isSelected={selectedItemId === entry.item.id} isHighlighted={highlightedItemIds.has(entry.item.id)}
                  onClick={() => onSelectItem(entry.item)} />)}
          </div>
        )}
      </section>
    );
  });
}
