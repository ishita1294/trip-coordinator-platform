import { useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { problemMessage } from '../utils/problemMessage.js';

const explorationTimezones = [...new Set(['UTC', ...(Intl.supportedValuesOf?.('timeZone') || [])])];
const timezoneLabel = zone => zone.replaceAll('_', ' ').replaceAll('/', ' / ');
const NO_STATUS = { zone: '', failed: false };

function hoursValidation(hours) {
  for (const [label, day] of [['Default hours', hours], ...Object.entries(hours.overrides || {})]) {
    const minutes = value => (/^\d{2}:\d{2}(:00)?$/.test(value || '') ? Number(value.slice(0, 2)) * 60 + Number(value.slice(3, 5)) : NaN);
    const start = minutes(day.dayStart),
      end = minutes(day.dayEnd);
    if (!Number.isFinite(start) || !Number.isFinite(end) || start >= 1440 || end >= 1440)
      return `${label}: enter valid start and end times in whole minutes.`;
    if (day.endDayOffset !== 1 && end <= start)
      return `${label}: the end must be later than the start. For an overnight period, select the next-day checkbox.`;
    if (day.timeZone) {
      try {
        new Intl.DateTimeFormat('en', { timeZone: day.timeZone }).format();
      } catch {
        return `${label}: enter a valid IANA timezone in the form Area/City.`;
      }
    }
  }
  if (!Number.isInteger(hours.minimumRestMinutes) || hours.minimumRestMinutes < 0 || hours.minimumRestMinutes > 1440)
    return 'Rest / preparation warning must be between 0 and 24 hours in whole minutes.';
  return '';
}

// The start point and the page error belong to ExploreTab, so it hears about edits and saves through callbacks.
export default function ExplorationHours({
  tripId, userId, selectedDay, zone, windowZone, savedHours, savedVersion, open, onEdited, onSaveStart, onSaved, onStatus,
}) {
  const [draft, setDraft] = useState(null);
  const [saving, setSaving] = useState(false);
  const [feedback, setFeedback] = useState(null);
  const dirty = useRef(false),
    version = useRef(0),
    request = useRef(null),
    panel = useRef(null),
    dayNow = useRef(selectedDay),
    openHandled = useRef(open),
    zoneSavedFor = useRef('');
  dayNow.current = selectedDay;
  const draftZone = draft ? draft.overrides?.[selectedDay]?.timeZone || draft.timeZone || '' : '';
  // Every freshly loaded schedule replaces the draft unless the user has unsaved edits. Done during render so the panel
  // appears together with the schedule.
  const [syncedFrom, setSyncedFrom] = useState(null);
  if (savedHours !== syncedFrom) {
    setSyncedFrom(savedHours);
    if (savedHours && !dirty.current) {
      setDraft(savedHours);
      version.current = savedVersion;
    }
  }
  useEffect(() => () => request.current?.abort(), []);
  useEffect(() => () => onStatus(NO_STATUS), []);
  useEffect(() => {
    onStatus({ zone: draftZone, failed: Boolean(feedback?.error) });
  }, [draftZone, feedback?.error]);
  function editHours(key, value) {
    onEdited();
    dirty.current = true;
    setFeedback(null);
    setDraft(current => ({ ...current, [key]: value }));
  }
  function editDayHours(key, value) {
    editHours('overrides', { ...draft.overrides, [selectedDay]: { ...draft.overrides[selectedDay], [key]: value } });
  }
  // The Save button passes a click event (save the hours on screen); the time-zone step passes its own hours because state is stale.
  async function saveHours(changedHours) {
    if (saving) return;
    const hours = changedHours?.dayStart ? changedHours : draft;
    const invalid = hoursValidation(hours);
    if (invalid) {
      setFeedback({ error: true, message: invalid });
      return;
    }
    const controller = new AbortController();
    request.current = controller;
    setSaving(true);
    setFeedback(null);
    onSaveStart();
    const savingDay = selectedDay;
    const current = () => !controller.signal.aborted && request.current === controller && dayNow.current === savingDay;
    try {
      const response = await apiFetch(`/api/trips/${tripId}/explore/hours`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({ hours, version: version.current }),
      });
      const data = await response.json();
      if (!current()) return;
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to save exploration hours. Your changes have not been saved.'));
      dirty.current = false;
      version.current = data.version;
      setDraft(data.hours);
      setFeedback({ error: false, message: 'Exploration hours saved. Refreshing available windows…' });
      const refreshed = await onSaved(data.hours, data.version);
      if (current()) {
        setFeedback({
          error: !refreshed,
          message: refreshed
            ? 'Exploration hours saved. Available windows refreshed.'
            : 'Exploration hours saved, but available windows could not be refreshed. Retry availability before planning.',
        });
      }
    } catch (failure) {
      if (current()) setFeedback({ error: true, message: failure.message });
    } finally {
      if (request.current === controller) {
        request.current = null;
        setSaving(false);
      }
    }
  }
  // A Google zone for the start is a fact, so empty hours adopt it and save at once. A different saved zone is never touched.
  // Each starting point and day is tried once, so a failure cannot loop.
  useEffect(() => {
    if (!zone || !draft || saving || draftZone) return;
    const attempt = `${tripId}|${userId}|${selectedDay}|${zone}`;
    if (zoneSavedFor.current === attempt) return;
    zoneSavedFor.current = attempt;
    const day = draft.overrides?.[selectedDay];
    const withZone = day
      ? { ...draft, overrides: { ...draft.overrides, [selectedDay]: { ...day, timeZone: zone } } }
      : { ...draft, timeZone: zone };
    dirty.current = true;
    setDraft(withZone);
    saveHours(withZone);
  }, [zone, draft, draftZone, userId, selectedDay, saving]);
  // ExploreTab asks for the panel with a new object each time; a request made before this mount is ignored.
  useEffect(() => {
    if (!open || !draft || open === openHandled.current) return;
    openHandled.current = open;
    if (open.zone) {
      if (draft.overrides?.[selectedDay]) editDayHours('timeZone', open.zone);
      else editHours('timeZone', open.zone);
    }
    panel.current.open = true;
    panel.current
      .querySelector(draft.overrides?.[selectedDay] ? '[data-day-timezone]' : '[data-exploration-timezone]')
      ?.focus();
  }, [open]);
  if (!draft) return null;
  return (
    <details ref={panel} className="explore-details">
      <summary>Exploration hours</summary>
      <p className="explore-muted">
        Personal preferences. Day end means stop exploring; bookings stay unchanged. To end after midnight, select the next-day
        checkbox.
      </p>
      {savedHours && (
        <p className="explore-muted">
          Saved default: {savedHours.dayStart.slice(0, 5)}–{savedHours.dayEnd.slice(0, 5)}
          {savedHours.endDayOffset === 1 ? ' (next day)' : ''} ·{' '}
          {savedHours.timeZone || 'Timezone derived from scheduled activities'}
        </p>
      )}
      <fieldset disabled={saving} style={{ border: 0, padding: 0, margin: 0 }}>
        <label className="explore-field">
          Default day start
          <input type="time" value={draft.dayStart} onChange={event => editHours('dayStart', event.target.value)} />
        </label>
        <label className="explore-field">
          Default day end
          <input type="time" value={draft.dayEnd} onChange={event => editHours('dayEnd', event.target.value)} />
        </label>
        <label>
          <input
            type="checkbox"
            checked={draft.endDayOffset === 1}
            onChange={event => editHours('endDayOffset', event.target.checked ? 1 : 0)}
          />{' '}
          Default end is next day
        </label>
        <label className="explore-field">
          Exploration timezone
          <select
            data-exploration-timezone
            value={draft.timeZone || ''}
            onChange={event => editHours('timeZone', event.target.value || null)}
          >
            <option value="">Choose a timezone (or use verified schedule context)</option>
            {[...new Set([...explorationTimezones, ...(draft.timeZone ? [draft.timeZone] : [])])].map(name => (
              <option key={name} value={name}>
                {timezoneLabel(name)}
              </option>
            ))}
          </select>
        </label>
        <label className="explore-field">
          Rest / preparation warning below (hours)
          <input
            type="number"
            min="0"
            max="24"
            step="0.5"
            value={draft.minimumRestMinutes / 60}
            onChange={event => editHours('minimumRestMinutes', Number(event.target.value) * 60)}
          />
        </label>
        {selectedDay && (
          <>
            <label>
              <input
                type="checkbox"
                checked={!!draft.overrides?.[selectedDay]}
                onChange={event => {
                  const overrides = { ...draft.overrides };
                  if (event.target.checked)
                    overrides[selectedDay] = {
                      dayStart: draft.dayStart,
                      dayEnd: draft.dayEnd,
                      endDayOffset: draft.endDayOffset,
                      timeZone: windowZone || draft.timeZone,
                    };
                  else delete overrides[selectedDay];
                  editHours('overrides', overrides);
                }}
              />{' '}
              Different hours on {selectedDay}
            </label>
            {draft.overrides?.[selectedDay] && (
              <>
                <label className="explore-field">
                  This day's start
                  <input
                    type="time"
                    value={draft.overrides[selectedDay].dayStart}
                    onChange={event => editDayHours('dayStart', event.target.value)}
                  />
                </label>
                <label className="explore-field">
                  This day's end
                  <input
                    type="time"
                    value={draft.overrides[selectedDay].dayEnd}
                    onChange={event => editDayHours('dayEnd', event.target.value)}
                  />
                </label>
                <label>
                  <input
                    type="checkbox"
                    checked={draft.overrides[selectedDay].endDayOffset === 1}
                    onChange={event => editDayHours('endDayOffset', event.target.checked ? 1 : 0)}
                  />{' '}
                  End on the following date
                </label>
                <label className="explore-field">
                  This day's timezone
                  <select
                    data-day-timezone
                    value={draft.overrides[selectedDay].timeZone || ''}
                    onChange={event => editDayHours('timeZone', event.target.value || null)}
                  >
                    <option value="">Use default exploration timezone</option>
                    {[
                      ...new Set([
                        ...explorationTimezones,
                        ...(draft.overrides[selectedDay].timeZone ? [draft.overrides[selectedDay].timeZone] : []),
                      ]),
                    ].map(name => (
                      <option key={name} value={name}>
                        {timezoneLabel(name)}
                      </option>
                    ))}
                  </select>
                </label>
              </>
            )}
          </>
        )}
      </fieldset>
      <button type="button" disabled={saving} onClick={saveHours}>
        {saving ? 'Saving…' : 'Save exploration hours'}
      </button>
      {feedback && (
        <p
          role={feedback.error ? 'alert' : 'status'}
          className={feedback.error ? 'status-message error' : 'explore-muted'}
        >
          {feedback.message}
        </p>
      )}
    </details>
  );
}
