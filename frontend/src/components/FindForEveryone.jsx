import { useEffect, useState } from 'react';
import { findMeetingPlaces, findPlacesForEveryone, meetingSearchBias } from '../api/groupExploreApi.js';
import { proposePlan } from '../api/proposalsApi.js';
import { createPoll } from '../api/pollsApi.js';
import { readMembers } from '../api/membersApi.js';
import { formatDayTimeWithZone, formatTime, zoneAbbreviation } from '../utils/dateFormat.js';
import { localDateTime, localInstant } from '../utils/exploreTime.js';
import { aboutTravel } from '../utils/planPreview.js';
import { attribution } from '../utils/attribution.jsx';
import { activityLabel, PREFERENCES } from './ActivityChoice.jsx';
import NoteField from './NoteField.jsx';
import PlacePicker from './PlacePicker.jsx';
import { DestinationChoice, useDestination } from './PlanSetup.jsx';

function MeetingPoint({ tripId, userId, date, onChoose }) {
  const [bias, setBias] = useState(null);
  const [query, setQuery] = useState('');
  const [choices, setChoices] = useState([]);
  const [status, setStatus] = useState('');
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    // Without it the search still works, just less locally.
    meetingSearchBias(tripId, userId, date).then(setBias, () => {});
  }, [tripId, userId, date]);

  async function find() {
    setLoading(true);
    setStatus('');
    setChoices([]);
    try {
      const found = await findMeetingPlaces(tripId, userId, query.trim(), bias);
      setChoices(found);
      if (!found.length) setStatus('No matching places found. Try a more specific name or address.');
    } catch (failure) {
      setStatus(failure.message);
    } finally {
      setLoading(false);
    }
  }

  return <>
    <p>Where will you all meet? Pick a meeting point to search from.</p>
    <PlacePicker meeting
      view={{ query, choices, status, loading, attribution, sameMeeting: true, manualOpen: true, hasBias: !!bias }}
      actions={{ changeQuery: setQuery, find, confirmMeeting: onChoose }} />
  </>;
}

function Propose({ tripId, place, timeZone, proposed, onProposed }) {
  const destination = useDestination(tripId);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function propose(chosenDestinationId) {
    setBusy(true);
    setError('');
    try {
      const destinationId = chosenDestinationId || place.destinationId || await destination.pick();
      if (!destinationId) return;
      await proposePlan(tripId, {
        title: 'Explore stop', // the server replaces it
        startDateTime: place.startsAt,
        endDateTime: place.endsAt,
        timeZone,
        placeId: place.placeId,
        warnings: place.warnings,
        destinationId,
      });
      onProposed(place.placeId);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  if (proposed) return <p role="status">Proposed to the group. Open the Group tab to see the votes.</p>;
  return <>
    {destination.choosing
      ? <DestinationChoice destination={destination} busy={busy} action="Propose to the group" onCheck={propose} />
      : <button type="button" disabled={busy} onClick={() => propose()}>Propose to the group</button>}
    {error && <p role="alert">{error}</p>}
  </>;
}

function startInstant(local, zone) {
  try {
    return new Date(localInstant(local, zone));
  } catch {
    // The clocks skip or repeat this time. Like the server, read it with the offset from before the change.
    const wall = Date.parse(`${local}Z`);
    const dayBefore = new Date(wall - 24 * 60 * 60 * 1000);
    return new Date(wall - (Date.parse(`${localDateTime(dayBefore, zone)}Z`) - dayBefore.getTime()));
  }
}

function SendPoll({ tripId, userId, places, timeZone, windowStart, onSent }) {
  const destination = useDestination(tripId);
  const [decideBy, setDecideBy] = useState('');
  const [note, setNote] = useState('');
  const [others, setOthers] = useState([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const startsAt = startInstant(windowStart.slice(0, 16), timeZone);
  const viewerZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const latest = localDateTime(startsAt, viewerZone).slice(0, 16);

  useEffect(() => {
    // Without them the note can still be written, just with no one to mention.
    readMembers(tripId).then(members => setOthers(members.filter(member => member.user.id !== userId)), () => {});
  }, [tripId, userId]);

  async function send(chosenDestinationId) {
    setError('');
    if (!decideBy) {
      setError('Choose a time to decide by.');
      return;
    }
    if (new Date(decideBy) >= startsAt) {
      setError(`The decide-by time has to be before ${formatDayTimeWithZone(startsAt)}.`);
      return;
    }
    setBusy(true);
    try {
      const destinationId = chosenDestinationId || places[0].destinationId || await destination.pick();
      if (!destinationId) return;
      await createPoll(tripId, {
        windowStart,
        timeZone,
        decideBy: new Date(decideBy).toISOString(),
        destinationId,
        note,
        options: places.map(place => ({
          placeId: place.placeId,
          startDateTime: place.startsAt,
          endDateTime: place.endsAt,
          warnings: place.warnings,
        })),
      });
      onSent();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <label className="explore-field">
      Decide by ({zoneAbbreviation(decideBy || startsAt)}) <span>Before {formatDayTimeWithZone(startsAt)}</span>
      <input type="datetime-local" max={latest} value={decideBy} onChange={event => setDecideBy(event.target.value)} />
    </label>
    <NoteField label="Note (optional, type @ to mention someone)" value={note} onChange={setNote} members={others} />
    {destination.choosing
      ? <DestinationChoice destination={destination} busy={busy} action="Send as a poll" onCheck={send} />
      : <button type="button" disabled={busy} onClick={() => send()}>Send as a poll</button>}
    {error && <p role="alert">{error}</p>}
  </>;
}

function Places({ tripId, userId, places, timeZone, windowStart, proposedIds, onProposed }) {
  const [tickedIds, setTickedIds] = useState([]);
  const [pollSent, setPollSent] = useState(false);
  const ticked = places.filter(place => tickedIds.includes(place.placeId));

  function tick(placeId) {
    setPollSent(false);
    setTickedIds(current => current.includes(placeId) ? current.filter(id => id !== placeId) : [...current, placeId]);
  }

  function sent() {
    setTickedIds([]);
    setPollSent(true);
  }

  // Several places often credit the same source.
  const sources = new Map(places.flatMap(place => place.attributions).map(source => [source.name, source]));
  return <>
    <ul className="everyone-places">
      {places.map(place => <li key={place.placeId} className="explore-card">
        <h4>{place.name}</h4>
        {place.address && <p className="explore-muted">{place.address}</p>}
        <p>
          {formatTime(place.startsAt)} – {formatTime(place.endsAt)}
          {place.travelMinutes != null && ` · ${aboutTravel(place.travelMinutes)} to get there`}
        </p>
        {[...place.dietChecks, ...place.warnings].map(check => <p key={check} className="explore-availability">{check}</p>)}
        {place.mapsUri && <p><a href={place.mapsUri} target="_blank" rel="noreferrer">View on Google Maps ↗</a></p>}
        <label className="everyone-tick">
          <input type="checkbox" checked={tickedIds.includes(place.placeId)}
            disabled={ticked.length === 3 && !tickedIds.includes(place.placeId)} onChange={() => tick(place.placeId)} />
          Add to poll
        </label>
        <Propose tripId={tripId} place={place} timeZone={timeZone}
          proposed={proposedIds.includes(place.placeId)} onProposed={onProposed} />
      </li>)}
    </ul>
    {places.length > 1 && ticked.length < 2 && !pollSent &&
      <p className="explore-muted">Tick 2 or 3 places to send them as a poll.</p>}
    {ticked.length >= 2 &&
      <SendPoll tripId={tripId} userId={userId} places={ticked} timeZone={timeZone} windowStart={windowStart} onSent={sent} />}
    {pollSent && <p role="status">Poll sent to the group. Open the Group tab to see the votes.</p>}
    <p className="explore-google" translate="no">Google Maps</p>
    <p className="explore-attribution">{attribution([...sources.values()])}</p>
  </>;
}

export function ProposedPlaces({ tripId, userId, places, timeZone, windowStart }) {
  const [proposedIds, setProposedIds] = useState([]);
  if (!places) return null;
  return <div className="everyone-search">
    <Places tripId={tripId} userId={userId} places={places} timeZone={timeZone} windowStart={windowStart}
      proposedIds={proposedIds} onProposed={id => setProposedIds(current => [...current, id])} />
  </div>;
}

export default function FindForEveryone({ tripId, userId, date, window, onTimesChanged, onTimesChecked }) {
  const [open, setOpen] = useState(false);
  const [activity, setActivity] = useState('');
  const [meetingPoint, setMeetingPoint] = useState(null);
  const [searching, setSearching] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');

  async function search(startFrom = meetingPoint) {
    setSearching(true);
    setResult(null);
    setError('');
    try {
      setResult(await findPlacesForEveryone(tripId, {
        date,
        windowStart: window.localStart,
        windowEnd: window.localEnd,
        startPlaceId: startFrom?.id,
        activity: activity || undefined,
      }));
      onTimesChecked(date);
    } catch (failure) {
      if (failure.code === 'SHARED_WINDOW_CHANGED') {
        setOpen(false);
        onTimesChanged(date);
      } else {
        setError(failure.message);
      }
    } finally {
      setSearching(false);
    }
  }

  function toggle() {
    if (open) onTimesChecked(date);
    setOpen(!open);
  }

  function chooseMeetingPoint(place) {
    setMeetingPoint(place);
    search(place);
  }

  return <>
    <button type="button" className="link-button" aria-expanded={open} onClick={toggle}>
      Find places for everyone
    </button>
    {open && <div className="everyone-search">
      <label className="explore-field">
        What are you looking for? <span>Optional</span>
        <select value={activity} onChange={event => setActivity(event.target.value)}>
          <option value="">{activityLabel('ANYTHING')}</option>
          {Object.entries(PREFERENCES).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      {meetingPoint && <p className="explore-muted">
        Meeting at {meetingPoint.name}.{' '}
        <button type="button" className="link-button" disabled={searching} onClick={() => {
          setMeetingPoint(null);
          setResult({ status: 'NEEDS_MEETING_POINT', notes: [] });
        }}>Change</button>
      </p>}
      <button type="button" disabled={searching} onClick={() => search()}>Search</button>
      {searching && <p role="status">Finding places for everyone…</p>}
      {error && <p role="alert">{error}</p>}
      {result?.status === 'NEEDS_MEETING_POINT'
        && <MeetingPoint tripId={tripId} userId={userId} date={date} onChoose={chooseMeetingPoint} />}
      {result?.status === 'NOTHING_FITS' && <p role="status">Nothing fits that time for everyone.</p>}
      {result?.notes.map(note => <p key={note} role="status">{note}</p>)}
    </div>}
    <ProposedPlaces tripId={tripId} userId={userId} places={open && result?.status === 'FOUND' ? result.places : null}
      timeZone={result?.timeZone} windowStart={window.localStart} />
  </>;
}
