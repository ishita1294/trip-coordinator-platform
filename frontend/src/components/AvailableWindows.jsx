import { useState } from 'react';
import LocalDateTimeInput from './LocalDateTimeInput';
import { windowCommitment } from '../utils/journeyModes.js';
import { windowCalendarDate } from '../utils/exploreCalendar.js';
import { windowTooShort } from '../utils/windowLength';
import { formatDay } from '../utils/dateFormat.js';
import { calendarTime } from '../utils/calendarTime.js';
import { localInstant } from '../utils/exploreTime.js';
import { usePlaceNames } from '../hooks/usePlaceNames.js';
import { NEXT, PREVIOUS, stopTitle } from '../utils/stopNames.js';

const shortActivity = name => (name?.length > 28 ? `${name.slice(0, 27).trimEnd()}…` : name);

/**
 * True for the single "whole day" entry the server shows while an item on that day has no time zone (its id is
 * "day-<date>"). Its position next to that item cannot be known, so it must not be described as "after" it.
 */
export function isWholeDayEntry(window) {
  return Boolean(window) && window.id === `day-${window.localDate}`;
}

/**
 * The words after a free-time window's times: what it follows, what it runs up to, and why it cannot be used yet.
 * For the whole-day entry of a day with an item that has no time zone it only says which item needs the zone.
 * `commitment` is the booking that ends the window (or null) and `shorten` cuts long titles.
 */
export function windowNote(window, commitment, shorten, usable) {
  if (isWholeDayEntry(window) && window.before && window.status === 'CALENDAR_NEEDS_TIMEZONE') {
    return ` · Time zone needed for ${shorten(window.before.title)}`;
  }
  let note = window.before ? ` · After ${shorten(window.before.title)}` : '';
  if (commitment) note += `${window.before ? ' →' : ' · Before'} ${shorten(commitment.title)}`;
  if (window.status === 'ESTIMATED_AVAILABILITY') return `${note} · Estimated availability`;
  if (window.status === 'CALENDAR_NEEDS_TIMEZONE') return `${note} · Timezone needed`;
  return usable ? note : `${note} · Expected end / clarification needed`;
}

/** The window's end, or the selected window's commitment arrival time when that comes first. */
export function displayWindowEnd(item, opportunity, context) {
  const arrival =
    item.id === opportunity?.id && context?.next?.itineraryItemId === windowCommitment(item)?.itineraryItemId
      ? context?.next?.requiredArrivalAt
      : null;
  return arrival && item.latestEnd && Date.parse(arrival) < Date.parse(item.latestEnd) ? arrival : item.latestEnd;
}

/** The saved expected ends with the edited inputs applied; an emptied input removes that item's estimate. */
export function expectedEndsToApply(endEstimates, expectedEndInputs, opportunities, timeZoneClarifications) {
  const result = { ...endEstimates };
  for (const [id, value] of Object.entries(expectedEndInputs)) {
    const boundary = opportunities?.find(item => String(item.before?.itineraryItemId) === id)?.before;
    if (value) result[id] = localInstant(value, boundary?.timeZone || timeZoneClarifications[id]);
    else delete result[id];
  }
  return result;
}

// Day, window, expected end of the previous activity and its timezone. The schedule itself stays in ExploreTab;
// the exploration-hours panel is passed in as children because it sits in the middle.
export default function AvailableWindows({
  openEnded, userId, ownHours, schedule, days, selectedDay, opportunity, context, contextLoading, windowPreview, endEstimates,
  timeZoneClarifications, selectable, inspectable, load, onSelectWindow, onEdited, onError, onClarifyZone, onRememberZone,
  onSetHoursZone, children,
}) {
  const [expectedEndInputs, setExpectedEndInputs] = useState({});
  const { names } = usePlaceNames();
  const previousTitle = edge => stopTitle(edge, names, PREVIOUS);
  const nextTitle = edge => stopTitle(edge, names, NEXT);
  const withTitle = (edge, title) => edge && { ...edge, title };
  async function applyExpectedEnds() {
    onEdited();
    try {
      await load(false, expectedEndsToApply(endEstimates, expectedEndInputs, schedule?.opportunities, timeZoneClarifications));
    } catch (failure) {
      onError(failure.message);
    }
  }
  if (openEnded) return null;
  return (
    <>
      <label className="explore-field">
        Trip day
        <select
          value={selectedDay}
          onChange={event => {
            const date = event.target.value;
            const next =
              schedule?.opportunities.find(item => windowCalendarDate(item) === date && selectable(item)) ||
              schedule?.opportunities.find(item => windowCalendarDate(item) === date && inspectable(item));
            onSelectWindow(next, date);
          }}
        >
          <option value="">Choose a day</option>
          {days.map(date => (
            <option key={date} value={date}>
              {date}
            </option>
          ))}
        </select>
      </label>
      <label className="explore-field">
        Available window
        <select
          value={opportunity?.id || ''}
          onChange={event => onSelectWindow(schedule?.opportunities.find(item => item.id === event.target.value))}
        >
          <option value="">Choose an available window</option>
          {(schedule?.opportunities || [])
            .filter(item => windowCalendarDate(item) === selectedDay && !windowTooShort(item))
            .map(item => (
              <option
                key={item.id}
                value={item.id}
                title={[previousTitle(item.before), nextTitle(windowCommitment(item))].filter(Boolean).join(' → ')}
                disabled={!inspectable(item)}
              >
                {calendarTime(item.earliestStart, item.localEarliestStart, item.timeZone, {
                  ...(item.overnight ? { month: 'short', day: 'numeric' } : {}),
                  hour: 'numeric',
                  minute: '2-digit',
                })}
                –
                {calendarTime(displayWindowEnd(item, opportunity, context), item.localLatestEnd, item.timeZone, {
                  ...(item.overnight ? { month: 'short', day: 'numeric' } : {}),
                  hour: 'numeric',
                  minute: '2-digit',
                })}
                {windowCalendarDate(item) !== item.localDate
                  ? ` · Continuation from ${formatDay(item.localDate)} exploration hours`
                  : ''}
                {windowNote({ ...item, before: withTitle(item.before, previousTitle(item.before)) },
                  withTitle(windowCommitment(item), nextTitle(windowCommitment(item))), shortActivity, selectable(item))}
              </option>
            ))}
        </select>
      </label>
      {selectedDay && schedule && !schedule.opportunities.some(item => windowCalendarDate(item) === selectedDay
        && !windowTooShort(item)) && (
        <p className="explore-muted">No remaining window starts on this day.</p>
      )}
      {opportunity && windowCalendarDate(opportunity) !== opportunity.localDate && (
        <p className="explore-muted">
          Continuation of the {formatDay(opportunity.localDate)} exploration period.
          Its original hours and planning boundaries still apply.
        </p>
      )}
      {schedule?.opportunities.some(
        item => windowCalendarDate(item) === selectedDay && item.status === 'CALENDAR_NEEDS_TIMEZONE'
      ) && (
        <p className="explore-muted">
          Choose and save this day's exploration timezone before checking routes. Your device location does not set it.
          {schedule.hours && ownHours ? (
            <button type="button" onClick={onSetHoursZone}>
              Set exploration timezone
            </button>
          ) : (
            ' The selected traveler can update their exploration hours.'
          )}
        </p>
      )}
      {children}
      {opportunity?.reasonsByCode?.REST_TIME && (
        <p className="explore-muted">{opportunity.reasonsByCode.REST_TIME}</p>
      )}
      {!schedule && userId && (
        <p className="explore-muted">
          {contextLoading ? 'Loading available windows…' : 'Available windows could not be loaded. Retry availability.'}
        </p>
      )}
      {schedule && !schedule.opportunities.length && (
        <p>
          No supported free windows found in the remaining trip. Check your saved exploration hours; bookings outside those hours do
          not extend availability.
        </p>
      )}
      {opportunity?.before &&
        ((!opportunity.before.localEnd && !opportunity.before.end) || endEstimates[opportunity.before.itineraryItemId]) && (
          <>
            <LocalDateTimeInput
              label={`Expected end of ${previousTitle(opportunity.before)}`}
              value={expectedEndInputs[opportunity.before.itineraryItemId] || ''}
              onChange={value => {
                onEdited();
                setExpectedEndInputs(current => ({ ...current, [opportunity.before.itineraryItemId]: value }));
              }}
              help={`Your estimate only; the booking and completion status stay unchanged. ${
                opportunity.before.timeZone || 'Confirm this activity’s timezone below.'
              }`}
            />
            <button type="button" onClick={applyExpectedEnds}>
              Use expected ends
            </button>
          </>
        )}
      {[
        ...new Map(
          [opportunity?.before, windowCommitment(opportunity)]
            .filter(item => item && !item.timeZone)
            .map(item => [item.itineraryItemId, item])
        ).values(),
      ].map(item => (
        <p key={item.itineraryItemId} className="explore-muted">
          {item === opportunity.before ? previousTitle(item) : nextTitle(item)}: its scheduled timezone still needs item-specific clarification below. Setting exploration hours will not
          change this booking.
        </p>
      ))}
      {opportunity?.before && !opportunity.before.timeZone && (
        <label className="explore-field">
          Previous activity timezone
          <input
            value={timeZoneClarifications[opportunity.before.itineraryItemId] || ''}
            onChange={event => {
              onEdited();
              onClarifyZone(opportunity.before.itineraryItemId, event.target.value);
            }}
            placeholder="e.g. Area/City"
          />
        </label>
      )}
      {opportunity?.before && !opportunity.before.timeZone && opportunity.before.localEnd && (
        <button
          type="button"
          onClick={async () => {
            await onRememberZone(opportunity.before.itineraryItemId, timeZoneClarifications[opportunity.before.itineraryItemId]);
            load();
          }}
        >
          Use timezone for this window
        </button>
      )}
      {opportunity?.status === 'CALENDAR_NEEDS_TIMEZONE' &&
        opportunity.reasonsByCode?.RESOLVE_TIMEZONE && (
          <p role="status">{opportunity.reasonsByCode.RESOLVE_TIMEZONE}</p>
        )}
      {opportunity?.status === 'ESTIMATED_AVAILABILITY' && (
        <p className="explore-muted">Availability depends on your expected activity end.</p>
      )}
      {opportunity?.status === 'CALENDAR_NEEDS_TIMEZONE' &&
        !opportunity.reasonsByCode?.RESOLVE_TIMEZONE && (
          <p className="explore-muted">Calendar boundaries are known; timezone evidence is still needed for routing.</p>
        )}
      {windowPreview?.status === 'NO_DISCRETIONARY_TIME' && (
        <p role="status">
          {windowPreview.warnings?.[0] || 'Travel and the selected start leave no discretionary time in this window.'}
        </p>
      )}
      {windowPreview?.status === 'PROVISIONAL' && (
        <p role="status">{windowPreview.warnings?.[0] || 'Travel estimate unavailable.'}</p>
      )}
    </>
  );
}
