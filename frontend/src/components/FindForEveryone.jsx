import { useState } from 'react';
import { findMeetingPlaces, findPlacesForEveryone } from '../api/groupExploreApi.js';
import { proposePlan } from '../api/proposalsApi.js';
import { formatTime } from '../utils/dateFormat.js';
import { aboutTravel } from '../utils/planPreview.js';
import { attribution } from '../utils/attribution.jsx';
import { activityLabel, PREFERENCES } from './ActivityChoice.jsx';
import PlacePicker from './PlacePicker.jsx';
import { DestinationChoice, useDestination } from './PlanSetup.jsx';

function MeetingPoint({ tripId, userId, onChoose }) {
  const [query, setQuery] = useState('');
  const [choices, setChoices] = useState([]);
  const [status, setStatus] = useState('');
  const [loading, setLoading] = useState(false);

  async function find() {
    setLoading(true);
    setStatus('');
    setChoices([]);
    try {
      const found = await findMeetingPlaces(tripId, userId, query.trim());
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
      view={{ query, choices, status, loading, attribution, sameMeeting: true, manualOpen: true }}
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

function Places({ tripId, places, timeZone, proposedIds, onProposed }) {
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
        <Propose tripId={tripId} place={place} timeZone={timeZone}
          proposed={proposedIds.includes(place.placeId)} onProposed={onProposed} />
      </li>)}
    </ul>
    <p className="explore-google" translate="no">Google Maps</p>
    <p className="explore-attribution">{attribution([...sources.values()])}</p>
  </>;
}

export default function FindForEveryone({ tripId, userId, date, window, onTimesChanged, onTimesChecked }) {
  const [open, setOpen] = useState(false);
  const [activity, setActivity] = useState('');
  const [meetingPoint, setMeetingPoint] = useState(null);
  const [searching, setSearching] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [proposedIds, setProposedIds] = useState([]);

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
        && <MeetingPoint tripId={tripId} userId={userId} onChoose={chooseMeetingPoint} />}
      {result?.status === 'NOTHING_FITS' && <p role="status">Nothing fits that time for everyone.</p>}
      {result?.notes.map(note => <p key={note} role="status">{note}</p>)}
      {result?.status === 'FOUND' && <Places tripId={tripId} places={result.places} timeZone={result.timeZone}
        proposedIds={proposedIds} onProposed={id => setProposedIds(current => [...current, id])} />}
    </div>}
  </>;
}
