import { useState } from 'react';
import FindForEveryone from './FindForEveryone.jsx';
import ItineraryCard from './ItineraryCard.jsx';
import { formatDay, formatTime, dateKey } from '../utils/dateFormat.js';
import { dayZoneNote, overlapWarning } from '../utils/itineraryDays.js';
import { zoneTimeLabel } from '../utils/timeZones.js';

function timeRange(start, end) {
  const crossesMidnight = dateKey(start) !== dateKey(end);
  const endLabel = crossesMidnight ? `${formatDay(end)}, ${formatTime(end)}` : formatTime(end);
  return `${formatTime(start)} – ${endLabel}`;
}

const CANT_TELL = {
  TIME_ZONE: name => `${name} has a plan without a confirmed time zone`,
  MIXED_TIME_ZONES: name => `${name} has plans in more than one time zone that day`,
  UNASSIGNED_PLAN: () => 'a group plan has nobody assigned yet',
  MISSING_DETAILS: name => `${name} has a plan with details missing`,
};

function sharedLabel(window, memberCount, zone) {
  const range = timeRange(window.localStart, window.localEnd);
  const times = zone ? `${range} ${zone}` : range;
  if (!window.busy.length) return `${times} · Everyone’s free`;
  const names = new Intl.ListFormat('en-GB').format(window.busy);
  const verb = window.busy.length === 1 ? 'is' : 'are';
  return `${window.freeCount} of ${memberCount} free ${times} · ${names} ${verb} busy`;
}

function cantTellLines(day) {
  const lines = day.cantTell.map(({ name, reason }) => `Can’t tell yet: ${CANT_TELL[reason](name)}`);
  return [...new Set(lines)];
}

const upToMinute = localDateTime => localDateTime.slice(0, 16);

function sameTimes(freeWindow, sharedWindow) {
  return upToMinute(freeWindow.localEarliestStart) === upToMinute(sharedWindow.localStart)
    && upToMinute(freeWindow.localLatestEnd) === upToMinute(sharedWindow.localEnd);
}

function findMatchingFreeRow(rows, window, zone) {
  // Matching clock times only mean the same moment when both are in the day's zone.
  if (zone || window.busy.length) return -1;
  return rows.findIndex(row => row.kind === 'free' && sameTimes(row.window, window));
}

function withSharedRows(day, togetherDay) {
  if (!togetherDay) return day.entries;
  const sameZone = togetherDay.timeZone === day.timeZone;
  const zone = sameZone ? '' : zoneTimeLabel(togetherDay.timeZone, new Date(`${day.date}T12:00:00Z`));
  const rows = [...day.entries];
  for (const window of togetherDay.windows) {
    const match = findMatchingFreeRow(rows, window, zone);
    if (match >= 0) {
      rows[match] = { ...rows[match], shared: window };
    } else {
      rows.push({
        kind: 'shared',
        at: window.localStart,
        until: window.localEnd,
        label: sharedLabel(window, togetherDay.memberCount, zone),
        shared: window.busy.length ? null : window,
      });
    }
  }
  return rows.sort((first, second) => String(first.at).localeCompare(String(second.at)));
}

function togetherNotes(togetherDay) {
  if (togetherDay.cantTell.length) return cantTellLines(togetherDay);
  return togetherDay.windows.length ? [] : ['No free time together'];
}

function TogetherLine({ text, children }) {
  return <div className="itinerary-free"><span>{text}</span>{children}</div>;
}

function FreeTime({ window, everyoneFree, onFindThingsToDo, children }) {
  const range = timeRange(window.localEarliestStart, window.localLatestEnd);
  return (
    <div className="itinerary-free">
      <span>{everyoneFree ? `${range} · Everyone’s free` : `Free ${range}`}</span>
      <button type="button" className="link-button" onClick={() => onFindThingsToDo(dateKey(window.localEarliestStart), window)}>
        Find things to do
      </button>
      {children}
    </div>
  );
}

export default function ItineraryTimeline({
  days, together, placeNames = {}, namesLoading, conflictedItemIds, memberCount, currentMemberId,
  highlightedItemIds, selectedItemId, onSelectItem, onFindThingsToDo, onAddToDay, tripId, userId, onTimesChanged,
}) {
  const [changedDate, setChangedDate] = useState(null);
  function timesChanged(date) {
    setChangedDate(date);
    onTimesChanged();
  }
  const timesChecked = date => setChangedDate(current => (current === date ? null : current));
  return days.map(day => {
    const itemCount = day.entries.filter(entry => entry.kind === 'item').length;
    const zoneNote = dayZoneNote(day);
    const togetherDay = together.find(entry => entry.date === day.date);
    const dayItems = day.entries.filter(entry => entry.kind === 'item').map(entry => entry.item);
    const rows = withSharedRows(day, togetherDay);
    const searchFor = shared => shared && (
      <FindForEveryone tripId={tripId} userId={userId} date={day.date} window={shared}
        onTimesChanged={timesChanged} onTimesChecked={timesChecked} />
    );
    const renderRow = entry => {
      if (entry.kind === 'shared') {
        return <TogetherLine key={`shared-${entry.at}-${entry.until}`} text={entry.label}>{searchFor(entry.shared)}</TogetherLine>;
      }
      if (entry.kind === 'free') {
        return <FreeTime
          key={`free-${entry.window.id || entry.at}-${entry.window.localLatestEnd}`}
          window={entry.window}
          everyoneFree={!!entry.shared}
          onFindThingsToDo={onFindThingsToDo}>{searchFor(entry.shared)}</FreeTime>;
      }
      return <ItineraryCard key={entry.item.id} item={entry.item} placeName={placeNames[entry.item.id]}
        namesLoading={namesLoading} dayCity={day.city}
        memberCount={memberCount} currentMemberId={currentMemberId}
        hasOpenConflict={conflictedItemIds.has(entry.item.id)}
        isSelected={selectedItemId === entry.item.id} isHighlighted={highlightedItemIds.has(entry.item.id)}
        warning={overlapWarning(entry.item, dayItems)}
        onClick={() => onSelectItem(entry.item)} />;
    };
    return (
      <section className="itinerary-day" key={day.date || 'unscheduled'} id={day.date ? `day-${day.date}` : undefined}
        aria-label={day.date ? formatDay(day.date) : 'Unscheduled'}>
        <div className="itinerary-day-heading">
          <h3>{day.date ? formatDay(day.date) : 'Unscheduled'}</h3>
          {zoneNote && <span className="itinerary-day-zone">{zoneNote}</span>}
          {itemCount > 0 && <span>{`${itemCount} ${itemCount === 1 ? 'item' : 'items'}`}</span>}
          {day.date && onAddToDay && (
            <button type="button" className="link-button" onClick={() => onAddToDay(day.date, null)}>Add to this day</button>
          )}
        </div>
        {itemCount === 0 && (
          <div className="itinerary-day-empty">
            <p>Nothing planned yet</p>
            {day.date && onFindThingsToDo && (
              <button type="button" className="link-button" onClick={() => onFindThingsToDo(day.date, null)}>Find things to do</button>
            )}
          </div>
        )}
        {rows.length > 0 && <div className="itinerary-day-items">{rows.map(renderRow)}</div>}
        {togetherDay && togetherNotes(togetherDay).map(note => <TogetherLine key={note} text={note} />)}
        {changedDate === day.date && <p role="status">Those free times have changed. These are the latest ones.</p>}
      </section>
    );
  });
}
