import { useEffect, useRef, useState } from 'react';

import { apiFetch } from '../api/authenticatedApi.js';
import { saveItemZone } from '../api/itineraryApi.js';
import { loadPreferences } from '../api/recommendationsApi.js';

import { useMeetingLookup } from '../hooks/useMeetingLookup.js';
import { useOriginSearch } from '../hooks/useOriginSearch.js';
import { useTripTravellers } from '../hooks/useTripTravellers.js';

import ActivityChoice from './ActivityChoice.jsx';
import AvailableWindows from './AvailableWindows.jsx';
import ExplorationHours from './ExplorationHours.jsx';
import ExploreActivityPlan, { planPanelKey, suggestedPlanStart, withoutHidden } from './ExploreActivityPlan.jsx';
import ExploreCardExtras from './ExploreCardExtras.jsx';
import ExploreComparisons from './ExploreComparisons.jsx';
import ExploreRecommendationCard from './ExploreRecommendationCard.jsx';
import HiddenPlacesPanel from './HiddenPlacesPanel.jsx';
import LocalDateTimeInput from './LocalDateTimeInput.jsx';
import PlacePicker from './PlacePicker.jsx';
import PreferencesPanel from './PreferencesPanel.jsx';
import PreviousActivity from './PreviousActivity.jsx';
import RestPlanner from './RestPlanner.jsx';
import StartPoint from './StartPoint.jsx';

import { areaHints } from '../utils/areaHints.js';
import { calendarTime, time } from '../utils/calendarTime.js';
import { formatDay } from '../utils/dateFormat.js';
import { debugOn } from '../utils/debugMode.js';
import { windowCalendarDate, nextCalendarCommitment, automaticTripDay } from '../utils/exploreCalendar.js';
import * as exploreOrigin from '../utils/exploreOrigin.js';
import { validPlaceId } from '../utils/exploreOrigin.js';
import { buildExploreRequest } from '../utils/exploreRequest.js';
import { localInstant, localDateTime } from '../utils/exploreTime.js';
import { windowCommitment, effectiveModes, sameModes, verifyModes } from '../utils/journeyModes.js';
import { freshObservation, selectedObservation } from '../utils/locationObservation.js';
import {
  currentContextStatus, statusLine, meetingPointState, shouldResolveMeetingPoint,
} from '../utils/meetingPointState.js';
import { meetingSearchText } from '../utils/meetingSearchText.js';
import { usePlaceNames } from '../hooks/usePlaceNames.js';
import { NEXT, PREVIOUS, stopPlace, stopTitle } from '../utils/stopNames.js';
import { tripHoursZone } from '../utils/openEndedStart.js';
import { searchStoppedByLimit } from '../utils/plainLimitMessage.js';
import { NO_TRANSIT_TIMETABLE, minutesPhrase, routeMinutes, transitTimetablesMissing } from '../utils/planPreview.js';
import { problemMessage } from '../utils/problemMessage.js';
import { forgetStart, loadRememberedStartOnce, readRememberedStart, rememberStart, startContextOf } from '../utils/rememberedStart.js';
import { searchBiasPoint } from '../utils/searchBias.js';
import { readUiSession, writeUiSession, uiKey, windowSelectionContext, matchesWindowSelectionContext } from '../utils/uiSession.js';
import { windowTooShort } from '../utils/windowLength.js';
import { kindWords, spreadByKind } from '../utils/spreadByKind.js';

const link = uri => (/^https?:\/\//i.test(uri || '') ? uri : undefined);

const placeTimezone = value => {
  if (typeof value !== 'string' || !(value === 'UTC' || value.includes('/'))) return null;
  try {
    new Intl.DateTimeFormat('en', { timeZone: value }).format();
    return value;
  } catch {
    return null;
  }
};

// Only these server statuses stop a search; any other status means the search ran.
const BLOCKING_CONTEXT_STATUSES = new Set(['NEEDS_SCHEDULE', 'NEEDS_ARRIVAL_REVIEW', 'NEEDS_TIMEZONE_RESOLUTION', 'NEEDS_TIMEZONE',
  'CONTEXT_LOOKUP_REQUIRED', 'DESTINATION_RESOLUTION_NEEDED', 'DESTINATION_LOOKUP_UNAVAILABLE']);

const STEP = { time: 1, start: 2, next: 3, activity: 4, mode: 5, more: 6, find: 7 };

const NO_START_POINT = {
  explicitOrigin: null,
  observation: null,
  originName: '',
  latitude: '',
  longitude: '',
  selectedPlaceTimezone: null,
};

export function AvoidedHiddenLine({ result }) {
  const kinds = result?.recommendation?.avoidedKinds || [];
  const hidden = result?.recommendation?.hiddenByAvoid || [];
  if (!kinds.length && !hidden.length) return null;
  const parts = [];
  const kindsWord = kinds.length === 1 ? 'kind of place' : 'kinds of places';
  if (kinds.length) parts.push(`Avoiding ${kinds.length} ${kindsWord} from your things to avoid`);
  if (hidden.length) parts.push(`${hidden.length} ${hidden.length === 1 ? 'place' : 'places'} hidden`);
  parts.push(hidden.length ? 'Show them' : 'Show');
  return <details className="explore-card notes-left-out">
    <summary>{parts.join(' · ')}</summary>
    {kinds.length > 0 && <ul aria-label="Kinds of places avoided">{kinds.map(kind => <li key={kind}>{kind}</li>)}</ul>}
    {hidden.length > 0 && <ul aria-label="Places hidden">
      {hidden.map(place => <li key={place.id}><strong>{place.name}</strong>{place.kind ? ` — ${place.kind}` : ''}</li>)}
    </ul>}
  </details>;
}

export function BeyondLimitLine({ result }) {
  const beyond = result?.recommendation?.beyondLimit;
  const places = beyond?.places || [];
  if (!places.length) return null;
  const limit = beyond.limitMinutes ? `your walking limit of ${beyond.limitMinutes} minutes` : 'your travel limits';
  return <details className="explore-card notes-left-out">
    <summary>{places.length} {places.length === 1 ? 'place' : 'places'} just beyond {limit} · Show them</summary>
    <ul>{places.map(place => <li key={`${place.name}-${place.minutes}`}>
      <strong>{place.name}</strong>{place.kind ? ` — ${place.kind}` : ''} · {place.minutes} min ({place.mode})</li>)}</ul>
    {beyond.limitMinutes && <p className="explore-muted">Allow a longer walk in Your preferences to include them.</p>}
  </details>;
}

const CUISINE_LINE = /^No (.+) places (within your walking limit|near your starting point) fit this time\.$/;

function joinWithOr(names) {
  return names.length < 2 ? names.join('') : `${names.slice(0, -1).join(', ')} or ${names[names.length - 1]}`;
}

function capitalised(name) {
  return name.replace(/(^|\s)(\p{L})/gu, (_, space, letter) => space + letter.toUpperCase());
}

export function combineCuisineNotices(notices) {
  const others = [];
  const names = [];
  let walking = false;
  (notices || []).forEach(line => {
    const found = CUISINE_LINE.exec(line);
    if (!found) return others.push(line);
    names.push(capitalised(found[1]));
    walking = walking || found[2] === 'within your walking limit';
  });
  if (!names.length) return { line: null, others };
  const where = walking ? 'fit your walking limit in this window. Try a longer walk or another window.'
    : 'near your starting point in this window. Try another window.';
  const line = `No ${joinWithOr(names)} places ${where}`;
  return { line, others };
}

export function ExploreRecommendationNotice({ notes, hasPlaces, searchStopped = false, onShowWithoutPreferences }) {
  if (!notes?.preferencesUsed) return null;
  const unapplied = notes.travelModesNotApplied || [];
  const nothingMatches = !searchStopped && !hasPlaces && notes.removedByPreferences > 0;
  return <div className="explore-recommendation-notice">
    {unapplied.length > 0 && <p role="status">Can’t apply yet: {unapplied.join(', ')}. These are not used to filter places.</p>}
    {combineCuisineNotices(notes.notices).others.map((line) => <p key={line} role="status">{line}</p>)}
    {nothingMatches && <p role="status">Nothing matches your preferences.{' '}
      <button type="button" onClick={onShowWithoutPreferences}>Show without preferences</button></p>}
  </div>;
}

function findNote(openEnded, boundedWindow) {
  if (openEnded) return 'Outbound travel and opening-hours evidence; no arrival deadline.';
  if (boundedWindow) return 'Travel and opening hours are checked against the selected window; no onward commitment is assumed.';
  return 'Travel, opening hours and your arrival deadline are checked together.';
}

function buttonLabel(busy, comparing, openEnded) {
  if (busy) return comparing ? 'Comparing plans…' : 'Finding options…';
  return openEnded ? 'Discover places' : 'Find places that fit';
}

/** The button submits the surrounding form; the screen's submit handler runs the search. */
function FindPlaces({ step, disabled, busy, comparing, openEnded, boundedWindow, whyDisabled }) {
  return (
    <div className="explore-search">
      <h3>{step}. Find places that fit</h3>
      <button className="explore-primary" disabled={disabled} type="submit">
        {buttonLabel(busy, comparing, openEnded)}
      </button>
      {whyDisabled && <p className="explore-muted" role="status" data-testid="find-disabled-reason">{whyDisabled}</p>}
      <p className="explore-muted">{findNote(openEnded, boundedWindow)}</p>
    </div>
  );
}

/**
 * Places left out of one search because they clearly clash with the traveller's trip notes: the list the server sent
 * (each with the AI's short reason). Nothing here is saved; it only lasts as long as the search result on screen.
 */
export function leftOutByNotes(result) {
  return result?.recommendation?.leftOutByNotes || [];
}

export function bringIntoResults(result, placeId) {
  const held = leftOutByNotes(result).find(entry => entry.candidate?.place?.id === placeId);
  if (!held) return result;
  const conditional = held.candidate.status === 'CONDITIONAL';
  return {
    ...result,
    feasible: conditional ? result.feasible : [...(result.feasible || []), held.candidate],
    conditional: conditional ? [...(result.conditional || []), held.candidate] : result.conditional,
    recommendation: {
      ...result.recommendation,
      leftOutByNotes: leftOutByNotes(result).filter(entry => entry !== held),
      placeFits: {
        ...result.recommendation.placeFits,
        [placeId]: { matchedInterests: [], dietNote: null, aiNote: held.reason || null },
      },
    },
  };
}

/**
 * The line under the results: "N places hidden because of your trip notes · Show them". Opening it lists each place with the
 * AI's short reason and a button to bring it into this result list. It is per search; nothing is saved.
 */
export function NotesLeftOutLine({ result, onBringBack }) {
  const held = leftOutByNotes(result);
  if (!held.length) return null;
  return <details className="explore-card notes-left-out">
    <summary>{held.length} {held.length === 1 ? 'place' : 'places'} hidden because of your trip notes · Show them</summary>
    <ul>{held.map(({ candidate, reason }) => <li key={candidate.place.id}>
      <strong>{candidate.place.name}</strong>{reason ? ` — ${reason}` : ''}{' '}
      <button type="button" onClick={() => onBringBack(candidate.place.id)}>Bring into the results</button></li>)}</ul>
  </details>;
}

function SortChoice({ value, onChange }) {
  return <p className="explore-sort">
    <label>Sort: <select value={value} onChange={event => onChange(event.target.value)}>
      <option value="best">Best match</option>
      <option value="nearest">Nearest first</option>
    </select></label>
  </p>;
}

export function SpreadByKind({ candidates, renderCard, fits, before }) {
  const { main, more } = spreadByKind(candidates, fits, before);
  return <>
    {main.map(renderCard)}
    {more.map(({ kind, candidates: rest }) => <details key={kind} className="explore-more-of-kind" style={{ gridColumn: '1 / -1' }}>
      <summary>{rest.length} more {kindWords(kind)}</summary>
      <div className="explore-result-grid">{rest.map(renderCard)}</div>
    </details>)}
  </>;
}

const SEARCH_MODE_OF = { walking: 'WALK', transit: 'TRANSIT', taxi: 'DRIVE', car: 'DRIVE' };
const ALL_MODES = ['WALK', 'DRIVE', 'TRANSIT'];
const MODE_LABELS = { WALK: 'Walking', DRIVE: 'Driving', TRANSIT: 'Transit' };

export function allowedJourneyModes(tripPreferences, ownPreferences) {
  const saved = [tripPreferences?.travelModes, ownPreferences?.travelModes].find(list => Array.isArray(list) && list.length > 0);
  if (!saved) return ALL_MODES;
  const allowed = ALL_MODES.filter(mode => saved.some(word => SEARCH_MODE_OF[word] === mode));
  return allowed.length ? allowed : ALL_MODES;
}

export function modeRefusal(mode, allowed) {
  if (!mode || allowed.includes(mode)) return null;
  const choices = allowed.map(item => MODE_LABELS[item]).join(' or ');
  return `${MODE_LABELS[mode] || 'That mode'} isn't one of your ways to travel. Add it in Your preferences, or choose ${choices}.`;
}

export function modeOptionLabel(mode, allowed) {
  return allowed.includes(mode) ? MODE_LABELS[mode] : `${MODE_LABELS[mode]} (not in your preferences)`;
}

/**
 * The muted note shown in the what-if box when the chosen way of travelling is not one of the saved ways. The what-if still runs
 * (it is only a comparison), so unlike {@link modeRefusal} this never blocks anything. Null when the mode is allowed or unset.
 */
export function modeComparisonNote(mode, allowed) {
  if (!mode || allowed.includes(mode)) return null;
  return `${MODE_LABELS[mode] || 'That mode'} isn't in your preferences - shown for comparison only.`;
}

/**
 * Finds the window in a freshly loaded list that is the same stretch of free time as the one the traveller had chosen.
 * Saving exploration hours can re-number the windows (for example once a time zone is known), so an exact id match is tried first
 * and then the same calendar day between the same two bookings. Returns null when nothing matches, so a window that really
 * disappeared is never replaced by a different one.
 */
export function findEquivalentWindow(windows, previous, calendarDateOf) {
  if (!previous || !Array.isArray(windows)) return null;
  const day = calendarDateOf(previous);
  const sameDay = windows.filter(item => calendarDateOf(item) === day);
  const exact = sameDay.find(item => item.id === previous.id);
  if (exact) return exact;
  const ends = item => `${item.before?.itineraryItemId ?? ''}|${item.after?.itineraryItemId ?? ''}`;
  const matches = sameDay.filter(item => ends(item) === ends(previous));
  return matches.length === 1 ? matches[0] : null;
}

/**
 * Decides whether pressing "Explore more places" is a continuation of the search already on screen (so the new cards are added
 * to the old ones) or really a new search. It exists because a search for a free window with no next commitment has no fixed start
 * time of its own: its start is "the window's start", so we must not call it out of date just because the clock moved on.
 */

function isWindowSearch(inputs) {
  return Boolean(inputs?.opportunity || inputs?.workflow === 'OPEN_ENDED');
}

/**
 * Returns the earlier result and inputs to continue from, or nulls when this must be a fresh search.
 * A window search can always be continued; a search with its own start time only while that start is still in the future.
 * Without an explicit start, the window's start is used so the continuation is asked for the same moment as the first search.
 */
export function continuationBase({ more, result, searchInputs, windowStart = null, now = Date.now() }) {
  if (!more || !result || !searchInputs) return { prior: null, priorInputs: null };
  const start = searchInputs.departureAt || windowStart;
  const usable = isWindowSearch(searchInputs) || (start && Date.parse(start) > now + 5000);
  if (!usable) return { prior: null, priorInputs: null };
  return { prior: result, priorInputs: { ...searchInputs, departureAt: start } };
}

/**
 * True when the new answer was worked out from the same start as the earlier one, so the cards may be combined.
 * For a window search the same window counts as the same start (the exact second moves with the clock); otherwise the start
 * times must match exactly, and an answer with no start at all only matches an earlier answer that had none either.
 */
export function sameStartForMore({ prior, data, priorInputs }) {
  if (!prior) return false;
  const before = prior.explorationStart?.explorationAt;
  const now = data?.explorationStart?.explorationAt;
  if (isWindowSearch(priorInputs)) return true;
  if (!before && !now) return true;
  return Boolean(before && now) && Date.parse(before) === Date.parse(now);
}

const LISTS = ['feasible', 'conditional', 'openEnded'];

/**
 * Finds the card of a place in the current results, so it can be kept in memory while the place is hidden. It remembers which list the
 * card was in, where, and which search it belongs to. Returns null when the place is not in the results.
 */
export function rememberHiddenCard(result, placeId) {
  for (const list of LISTS) {
    const index = (result?.[list] || []).findIndex(candidate => candidate.place.id === placeId);
    if (index >= 0) return { candidate: result[list][index], list, index, searchedAt: result.assessedAt };
  }
  return null;
}

/** True when a kept card belongs to the search now on screen (so it can be put back now rather than on the next search). */
export function belongsToThisSearch(kept, result) {
  return Boolean(kept && result && kept.searchedAt === result.assessedAt);
}

export function putBackHiddenCard(result, kept) {
  const list = [...(result[kept.list] || [])];
  if (list.some(candidate => candidate.place.id === kept.candidate.place.id)) return result;
  list.splice(Math.min(kept.index, list.length), 0, kept.candidate);
  return { ...result, [kept.list]: list };
}

/**
 * Decides what to put back after the Explore mode changes (into or out of "Explore without a time limit"). Switching resets the
 * selected window, which also wipes the starting point; if the traveller had chosen one, it is returned so it can be restored,
 * otherwise null (nothing to restore).
 */
export function startingPointToRestore(kept) {
  return kept && (kept.explicitOrigin || kept.observation) ? kept : null;
}

export function travelMinutes(candidate) {
  return routeMinutes(candidate?.outbound);
}

export function nearestFirst(candidates) {
  const key = candidate => travelMinutes(candidate) ?? Infinity;
  return (candidates || []).map((candidate, index) => ({ candidate, index }))
    .sort((a, b) => key(a.candidate) - key(b.candidate) || a.index - b.index)
    .map(item => item.candidate);
}

const STORAGE_KEY = 'explore-sort';

export function readSortChoice() {
  try {
    return sessionStorage.getItem(STORAGE_KEY) === 'nearest' ? 'nearest' : 'best';
  } catch {
    return 'best';
  }
}

export function saveSortChoice(choice) {
  try {
    sessionStorage.setItem(STORAGE_KEY, choice);
  } catch {
  }
}

export function windowAfterAdd(opportunities, lastEndsAt, day, usable, dayOf) {
  const lastEnd = Date.parse(lastEndsAt);
  if (!Number.isFinite(lastEnd)) return null;
  return (opportunities || [])
    .filter(item => usable(item) && dayOf(item) === day && Date.parse(item.earliestStart) >= lastEnd - 60000)
    .sort((a, b) => Date.parse(a.earliestStart) - Date.parse(b.earliestStart))[0] || null;
}

export function addedMessage(nextWindow) {
  const base = 'Added to your itinerary. Open Itinerary to view them. Your free time changed.';
  return nextWindow ? base : `${base} Choose a window to keep exploring.`;
}

export default function ExploreTab({ tripId, initialMembers, membersObservedAt, actorId, onItineraryChanged, isGroup }) {
  const { names } = usePlaceNames();
  const [endEstimates, setEndEstimates] = useState({});
  const [startTimeSupported, setStartTimeSupported] = useState(false);
  const [endingLocation, setEndingLocation] = useState(null);
  const [endingName, setEndingName] = useState('');
  const savedEndpointChoice = useRef(null);
  const [requestedStart, setRequestedStart] = useState('');
  const [windowPreview, setWindowPreview] = useState(null);
  const previewRequest = useRef(null);
  const previewAllowed = useRef(false);
  const [planAdded, setPlanAdded] = useState('');
  const planRows = useRef({ key: '', rows: [] });
  const [schedule, setSchedule] = useState(null);
  const [scheduleContext, setScheduleContext] = useState(null);
  const [availabilityFailed, setAvailabilityFailed] = useState(false);
  const [opportunity, setOpportunity] = useState(null);
  const shownPlace = name => stopPlace(name, opportunity?.before?.itineraryItemId, names);
  const selectedWindow = useRef(null);
  const [selectedDay, setSelectedDay] = useState('');
  const dayExplicit = useRef(false),
    calendarSelection = useRef(null);
  const autoSelected = useRef(false);
  const travelerRef = useRef(null);
  const [startPoint, setStartPointState] = useState(NO_START_POINT);
  const { explicitOrigin, observation, originName, latitude, longitude, selectedPlaceTimezone } = startPoint;
  function setStartPoint(change) {
    setStartPointState(current => ({ ...current, ...(typeof change === 'function' ? change(current) : change) }));
  }
  // What the server last confirmed for a start sent by place identity. Session only, never saved.
  const placeStartEcho = useRef(null);
  const uiSessionKey = uiKey(actorId, 'explore', tripId);
  const restoration = useRef(null);
  const [workflow, setWorkflow] = useState('AUTO');
  calendarSelection.current = { day: selectedDay, openEnded: workflow === 'OPEN_ENDED' };
  const [departureZone, setDepartureZone] = useState('');
  const [searchInputs, setSearchInputs] = useState(null);
  const [withoutPreferences, setWithoutPreferences] = useState(false);
  const [hiddenVersion, setHiddenVersion] = useState(0);
  const [hiddenIds, setHiddenIds] = useState(() => new Set());
  const hiddenCards = useRef(new Map());
  const [compareIds, setCompareIds] = useState([]);
  const [comparison, setComparison] = useState(null);
  const [scenarioMode, setScenarioMode] = useState('');
  const [delay, setDelay] = useState('');
  const [scenarioZone, setScenarioZone] = useState('');
  const [scenarioDeparture, setScenarioDeparture] = useState('');
  const [scenarioMinimum, setScenarioMinimum] = useState('');
  const [scenarioLead, setScenarioLead] = useState('');
  const scheduleRequest = useRef(null);
  const scheduleInputs = useRef(null);
  const scheduleRevision = useRef(null);
  const comparisonRequest = useRef(null);
  const { members, userId, setUserId, membersTrip } = useTripTravellers(tripId, actorId, initialMembers, membersObservedAt, {
    onStart: startTrip,
    onLoaded: chooseTraveller,
    onError: message => setError(message),
  });
  const [zone, setZone] = useState('');
  const [timeZoneClarifications, setTimeZoneClarifications] = useState({});
  const [mode, setMode] = useState('WALK');
  const [allowedModes, setAllowedModes] = useState(allowedJourneyModes());
  // Bumped when preferences are saved so the list below reloads.
  const [preferencesSaves, setPreferencesSaves] = useState(0);
  useEffect(() => {
    let current = true;
    Promise.all([loadPreferences(tripId), loadPreferences()])
      .then(([trip, own]) => current && setAllowedModes(allowedJourneyModes(trip, own)))
      .catch(() => current && setAllowedModes(allowedJourneyModes()));
    return () => { current = false; };
  }, [tripId, actorId, preferencesSaves]);
  const modeRefused = modeRefusal(mode, allowedModes);
  const scenarioNote = modeComparisonNote(scenarioMode, allowedModes);
  const [repositioningMode, setRepositioningMode] = useState('');
  const [onwardMode, setOnwardMode] = useState('');
  const restPlanner = useRef(null);
  const [preference, setPreference] = useState('ANYTHING');
  const [intent, setIntent] = useState('');
  const [context, setContext] = useState(null);
  const [contextLoading, setContextLoading] = useState(false);
  const [minimum, setMinimum] = useState('');
  const [destinationLat, setDestinationLat] = useState('');
  const [destinationLng, setDestinationLng] = useState('');
  const [lead, setLead] = useState('');
  const [commitment, setCommitment] = useState(null);
  const [result, setResult] = useState(null);
  const [searchFailure, setSearchFailure] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [sortBy, setSortBy] = useState(readSortChoice);
  const [locating, setLocating] = useState(false);
  const [expired, setExpired] = useState(false);
  const [staleMessage, setStaleMessage] = useState('');
  const request = useRef(null);
  const contextRequest = useRef(null);
  const requestVersion = useRef(0);
  const meeting = useMeetingLookup(tripId, {
    busy, commitment, context, contextLoading, requestVersion, invalidateRecommendations, loadContext,
  });
  const {
    placeId, setPlaceId, destinationChoices, setDestinationChoices, meetingPointQuery, setMeetingPointQuery,
    meetingLookupStatus, setMeetingLookupStatus, meetingLookupMessage, setMeetingLookupMessage,
    meetingLookupInFlight, meetingCheckedFor, meetingRequestedFor, findMeetingPoints,
  } = meeting;
  const search = useOriginSearch(
    {
      tripId, userId, workflow, busy, endingLocation, endEstimates, timeZoneClarifications, requestedStart, savedEndpointChoice,
      nextItemId: opportunity?.after?.itineraryItemId || (!opportunity ? context?.next?.itineraryItemId : null),
    },
    opportunity,
    startPoint,
    { selectedWindow, requestVersion, previewRequest, membersTrip },
    {
      error: setError,
      invalidate: invalidateRecommendations,
      searchBias: currentSearchBias,
      stopChoosingRest: () => restPlanner.current?.stopChoosing(),
      setEndingName,
      setEndingLocation,
      setStartPoint,
      setWindowPreview,
      windowGone: dropWindowAfterSave,
      endingSaved: applySavedEnding,
    }
  );
  const {
    endpointChoice, endpointChoiceStatus, savedUnknownAnswer, endpointPickerChoice,
    changingOrigin, setChangingOrigin, originSelection, setOriginSelection, manualOrigin, setManualOrigin,
    originQuery, setOriginQuery, originChoices, setOriginChoices, originStatus, setOriginStatus,
    originLoading, setOriginLoading, originRequest, originLookupKind, originPurpose,
    endpointDraft, endpointFeedback, endpointResolution, endpointSaving,
    setEndpointDraft, setEndpointFeedback, setEndpointResolution, setEndpointSaving,
    findOrigins, resolveStartingVenue, openStartingPlaces, resolveSavedEndpoint, openEndingPlaces, cancelEndpointEdit,
    changeEndpointChoice, saveEndingPlace,
  } = search;

  function dropWindowAfterSave() {
    clearSelectedWindow();
    setError('Activity ending location saved. Select a freshly calculated window.');
  }
  function applySavedEnding({ fresh, window, place, confirmed, previous }) {
    scheduleRevision.current = fresh.revision;
    setSchedule(fresh);
    chooseOpportunity(window, false);
    if (freshObservation(confirmed)) {
      setEndingLocation(confirmed);
      setEndingName(place.name);
      if (!previous.origin) {
        setStartPoint({
          latitude: String(place.coordinates.latitude),
          longitude: String(place.coordinates.longitude),
          observation: confirmed,
          originName: window.before?.endingEvidence?.name || place.name,
        });
      }
    }
    if (previous.origin) {
      const { coordinates } = previous.origin;
      setStartPoint({
        latitude: coordinates ? String(coordinates.latitude) : '',
        longitude: coordinates ? String(coordinates.longitude) : '',
        observation: previous.origin.observation,
        originName: previous.origin.name,
        explicitOrigin: previous.origin.explicitOrigin,
      });
    }
    setRequestedStart(previous.requestedStart);
  }

  function startTrip() {
    const newContext = restoration.current?.key !== uiSessionKey || restoration.current?.tripId !== tripId;
    if (!newContext) return false;
    restoration.current = { key: uiSessionKey, tripId, saved: readUiSession(uiSessionKey), ready: false };
    invalidateRecommendations();
    clearArrivalContext();
    setWorkflow('AUTO');
    setMode('WALK');
    setRepositioningMode('');
    setOnwardMode('');
    setPreference('ANYTHING');
    setIntent('');
    return true;
  }
  function chooseTraveller(data, newContext) {
    const saved = restoration.current.saved;
    const valid = id => data.some(member => String(member.user.id) === String(id));
    const previous = travelerRef.current;
    let selected = '';
    if (!newContext && valid(previous)) selected = previous;
    else if (saved?.version === 1 && valid(saved.userId)) selected = String(saved.userId);
    else if (data.length === 1) selected = String(data[0].user.id);
    if (!newContext && previous !== selected) {
      invalidateRecommendations();
      clearArrivalContext();
    }
    if (!selected) restoration.current.ready = true;
    return selected;
  }
  useEffect(
    () => () => {
      requestVersion.current++;
      request.current?.abort();
      previewRequest.current?.abort();
    },
    [tripId, actorId]
  );
  useEffect(() => {
    if (!restoration.current?.ready || restoration.current.key !== uiSessionKey || membersTrip.current !== tripId) return;
    writeUiSession(uiSessionKey, {
      version: 1,
      userId,
      selectedDay,
      dayExplicit: dayExplicit.current,
      windowId: opportunity?.id || null,
      windowContext: windowSelectionContext(opportunity),
      revision: schedule?.revision,
      openEnded: workflow === 'OPEN_ENDED',
      explicitOrigin,
      mode,
      repositioningMode,
      onwardMode,
      preference,
      intent,
      requestedStart,
    });
  }, [
    uiSessionKey,
    tripId,
    userId,
    selectedDay,
    opportunity,
    schedule?.revision,
    workflow,
    explicitOrigin,
    mode,
    repositioningMode,
    onwardMode,
    preference,
    intent,
    requestedStart,
  ]);
  useEffect(() => {
    if (!commitment?.itineraryItemId) return;
    const controller = new AbortController();
    apiFetch(`/api/trips/${tripId}/itinerary/items`, { signal: controller.signal })
      .then(response => (response.ok ? response.json() : null))
      .then(items => {
        if (controller.signal.aborted || !Array.isArray(items)) return;
        const location = items.find(item => item.id === commitment.itineraryItemId)?.reservation?.structuredLocation;
        const query = meetingSearchText(commitment, location);
        if (query) setMeetingPointQuery(current => current || query);
      })
      .catch(() => {});
    return () => controller.abort();
  }, [tripId, commitment?.itineraryItemId]);
  function currentSearchBias() {
    const contextualDestination =
      !opportunity || context?.next?.itineraryItemId === windowCommitment(opportunity)?.itineraryItemId ? context?.next?.destination : null;
    return searchBiasPoint({ opportunity, contextualDestination, earlierStart: earlierConfirmedStart() });
  }

  function earlierConfirmedStart() {
    const own = explicitOrigin?.coordinates;
    if (own) return own;
    const all = [...rememberedOrigins.current.values()].filter(v => v.explicitOrigin?.coordinates);
    return all.length ? all[all.length - 1].explicitOrigin.coordinates : null;
  }
  const rememberedOrigins = useRef(new Map());
  const explicitOriginNow = useRef(null);
  const [rememberedStartProblem, setRememberedStartProblem] = useState('');
  useEffect(() => {
    explicitOriginNow.current = explicitOrigin;
    if (explicitOrigin) setRememberedStartProblem('');
    const windowId = selectedWindow.current;
    if (windowId && explicitOrigin && observation) {
      rememberedOrigins.current.set(windowId, { explicitOrigin, observation, name: originName, zone: selectedPlaceTimezone });
      rememberStart(userId, tripId, explicitOrigin);
    }
  }, [explicitOrigin, observation, originName, selectedPlaceTimezone]);
  function fillStartContext(placeId) {
    if (!userId) return;
    loadRememberedStartOnce(userId, tripId, placeId, () =>
      apiFetch(`/api/trips/${tripId}/explore/origin-place?userId=${encodeURIComponent(userId)}&placeId=${encodeURIComponent(placeId)}`)
    ).then(answer => {
      if (answer.ok && answer.place?.id === placeId)
        setStartPoint(current => ({
          selectedPlaceTimezone: current.selectedPlaceTimezone || startContextOf(answer.place, placeTimezone(answer.place.timeZone)),
        }));
    });
  }
  async function restoreRememberedStart(windowId) {
    const saved = readRememberedStart(userId, tripId);
    if (!saved || !userId) return;
    try {
      const answer = await loadRememberedStartOnce(userId, tripId, saved.placeId, () =>
        apiFetch(
`/api/trips/${tripId}/explore/origin-place?userId=${encodeURIComponent(userId)}&placeId=${encodeURIComponent(saved.placeId)}`
)
      );
      if (!answer.ok) {
        if (answer.status === 404 || answer.status === 400) forgetStart(userId, tripId);
        console.warn(`Remembered starting place could not be loaded (HTTP ${answer.status}).`);
        if (selectedWindow.current === windowId && !explicitOriginNow.current)
          setRememberedStartProblem('Your remembered starting place could not be loaded. Choose a starting place.');
        return;
      }
      const place = answer.place;
      if (selectedWindow.current !== windowId || explicitOriginNow.current || !place?.coordinates || place.id !== saved.placeId) return;
      setStartPoint({
        explicitOrigin: { id: place.id, name: place.name, address: place.address || '', coordinates: place.coordinates },
        selectedPlaceTimezone: startContextOf(place, placeTimezone(place.timeZone)),
        latitude: String(place.coordinates.latitude),
        longitude: String(place.coordinates.longitude),
        observation: selectedObservation(),
        originName: place.name,
      });
      setOriginSelection(place.id);
      originLookupKind.current = 'MANUAL';
      setOriginStatus(`Starting from ${shownPlace(place.name)}.`);
      setRememberedStartProblem('');
    } catch (failure) {
      console.warn('Remembered starting place could not be loaded.', failure);
      if (selectedWindow.current === windowId && !explicitOriginNow.current)
        setRememberedStartProblem('Your remembered starting place could not be loaded. Choose a starting place.');
    }
  }
  // One place-details call for an activity added from Explore; remembered so the safety-net effect never asks twice.
  function resolveMeetingPoint(itemId) {
    meetingRequestedFor.current = itemId;
    loadContext(itemId);
  }
  // `quiet` keeps the meeting-point list on screen while asking, instead of the "Checking..." state that replaces it.
  function loadContext(itemId = null, nameQuery = null, quiet = false) {
    contextRequest.current?.abort();
    setError('');
    if (nameQuery !== null) {
      setMeetingLookupStatus('LOADING');
      setMeetingLookupMessage('Finding matching meeting points…');
      setDestinationChoices([]);
      setPlaceId('');
      setDestinationLat('');
      setDestinationLng('');
    } else if (itemId && !quiet) {
      setMeetingLookupStatus('CHECKING');
      setMeetingLookupMessage('Checking the meeting point…');
    }
    const controller = new AbortController();
    contextRequest.current = controller;
    setContextLoading(true);
    apiFetch(
      `/api/trips/${tripId}/explore/context?userId=${encodeURIComponent(userId)}${itemId ? `&itineraryItemId=${itemId}` : ''}${
        nameQuery !== null ? `&meetingPointQuery=${encodeURIComponent(nameQuery.trim())}` : ''
      }`,
      { signal: controller.signal }
    )
      .then(async response => {
        const data = await response.json();
        if (!response.ok) throw new Error(problemMessage(data, 'Unable to load next commitment.'));
        return data;
      })
      .then(data => {
        if (!controller.signal.aborted) {
          setContext(data);
          setCommitment(data.next);
          setDestinationChoices(data.destinationChoices || []);
          if (nameQuery === null && itemId) {
            meetingCheckedFor.current = itemId;
            setMeetingLookupStatus('IDLE');
            setMeetingLookupMessage('');
          }
          if (nameQuery !== null) {
            const count = (data.destinationChoices || []).length;
            setMeetingLookupStatus(count ? 'RESULTS' : 'EMPTY');
            setMeetingLookupMessage(
              count
                ? `${count} matching ${count === 1 ? 'place' : 'places'} found. Select the actual meeting point, then confirm.`
                : 'No verified meeting points matched this booking. You can reopen the list to try again.'
            );
          }
        }
      })
      .catch(failure => {
        if (controller.signal.aborted && nameQuery === null && meetingRequestedFor.current === itemId) meetingRequestedFor.current = null;
        if (!controller.signal.aborted) {
          if (nameQuery !== null) {
            setMeetingLookupStatus('ERROR');
            setMeetingLookupMessage(`Meeting-point lookup failed: ${failure.message}`);
          } else {
            if (itemId) {
              setMeetingLookupStatus('IDLE');
              setMeetingLookupMessage('');
              setContext(current =>
                current?.status === 'CONTEXT_LOOKUP_REQUIRED' ? { ...current, status: 'DESTINATION_LOOKUP_UNAVAILABLE' } : current
              );
            }
            setError(failure.message);
          }
        }
      })
      .finally(() => {
        if (contextRequest.current === controller) {
          setContextLoading(false);
          contextRequest.current = null;
          meetingLookupInFlight.current = false;
        }
      });
    return () => {
      controller.abort();
    };
  }
  useEffect(() => {
    if (workflow === 'OPEN_ENDED' || !commitment?.startsAt || !userId) return;
    const delay = new Date(commitment.startsAt).getTime() - Date.now();
    if (delay <= 0 || delay > 2147483647) return;
    const timer = setTimeout(() => {
      clearSelectedWindow();
      setPlaceId('');
      setDestinationLat('');
      setDestinationLng('');
      setLead('');
      loadContext();
      loadOpportunities();
    }, delay + 10);
    return () => clearTimeout(timer);
  }, [tripId, userId, workflow, commitment?.itineraryItemId, commitment?.startsAt]);
  travelerRef.current = userId;
  scheduleInputs.current = { timeZoneClarifications, endEstimates };
  async function loadOpportunities(includeContext = false, suppliedEstimates = null, passiveSelection = false) {
    const { timeZoneClarifications, endEstimates } = scheduleInputs.current;
    const requestedWindow = selectedWindow.current;
    const expectedEnds = suppliedEstimates || endEstimates;
    scheduleRequest.current?.abort();
    const controller = new AbortController();
    scheduleRequest.current = controller;
    if (includeContext && !passiveSelection) setContextLoading(true);
    try {
      const response = await apiFetch(`/api/trips/${tripId}/explore/${includeContext ? 'bootstrap' : 'opportunities'}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({
          userId: Number(userId),
          expectedEnds,
          timeZoneClarifications: Object.fromEntries(Object.entries(timeZoneClarifications).filter(([, value]) => value.trim())),
          completedAt: {},
        }),
      });
      const payload = await response.json();
      const data = includeContext && response.ok ? payload.schedule : payload;
      if (controller.signal.aborted) return;
      if (!response.ok) {
        if (response.status === 409) clearSelectedWindow();
        throw new Error(problemMessage(data, 'Unable to read free-time opportunities.'));
      }
      const previouslySelected = selectedWindow.current;
      const selectionUnchanged = previouslySelected === requestedWindow;
      if (scheduleRevision.current && scheduleRevision.current !== data.revision) {
        clearSelectedWindow();
        contextRequest.current?.abort();
        setContextLoading(false);
        setCommitment(null);
        setContext(null);
        setPlaceId('');
        setDestinationChoices([]);
        setDestinationLat('');
        setDestinationLng('');
        setLead('');
        setZone('');
        setError('Your schedule changed. Select a freshly calculated opportunity.');
      }
      if (includeContext) {
        setStartTimeSupported(payload.startTimeSchemaVersion >= 2);
        setScheduleContext({ ...payload.context, calendarCommitments: payload.calendarCommitments });
      }
      setAvailabilityFailed(false);
      scheduleRevision.current = data.revision;
      setSchedule(data);
      setEndEstimates(expectedEnds);
      const initializing = !autoSelected.current;
      if (initializing && workflow !== 'OPEN_ENDED') {
        autoSelected.current = true;
        const saved = restoration.current?.saved;
        if (saved?.version === 1 && String(saved.userId) === String(userId)) {
          restoreExploreSelections(saved, data, payload.context);
        } else {
          selectAutomaticDay(data, payload.context);
        }
        if (restoration.current) {
          restoration.current.ready = true;
        }
      }
      const today = automaticTripDay(data, payload.context);
      if (
        !initializing &&
        !dayExplicit.current &&
        !calendarSelection.current.openEnded &&
        today &&
        today !== calendarSelection.current.day &&
        autoSelected.current
      )
        selectAutomaticDay(data, payload.context);
      if (selectedWindow.current && !data.opportunities.some(item => item.id === selectedWindow.current)) clearSelectedWindow();
      const selected = data.opportunities.find(item => item.id === selectedWindow.current);
      if (selected) {
        if (dayExplicit.current && calendarSelection.current.day && windowCalendarDate(selected) !== calendarSelection.current.day)
          clearSelectedWindow();
        else setSelectedDay(windowCalendarDate(selected));
      }
      setOpportunity(current => (current ? data.opportunities.find(item => item.id === current.id) || null : null));
      if (suppliedEstimates !== null && previouslySelected && selectionUnchanged) {
        const refreshed = data.opportunities.find(item => item.id === previouslySelected);
        if (refreshed) chooseOpportunity(refreshed, true);
      }
      return data;
    } catch (failure) {
      if (!controller.signal.aborted) {
        setAvailabilityFailed(true);
        setError(failure.message);
      }
    } finally {
      if (scheduleRequest.current === controller) scheduleRequest.current = null;
      if (includeContext && !controller.signal.aborted && !contextRequest.current) setContextLoading(false);
    }
  }
  useEffect(() => {
    if (!userId || membersTrip.current !== tripId) return;
    loadOpportunities(true);
    const refresh = () => {
      if (document.visibilityState === 'visible' && !scheduleRequest.current) loadOpportunities(true, null, true);
    };
    window.addEventListener('focus', refresh);
    const timer = setInterval(refresh, 60000);
    return () => {
      scheduleRequest.current?.abort();
      clearInterval(timer);
      window.removeEventListener('focus', refresh);
    };
  }, [tripId, userId]);
  useEffect(() => {
    const bound = opportunity && !openEnded ? windowCommitment(opportunity) : null;
    if (!bound || !userId || contextLoading) return;
    if (
      shouldResolveMeetingPoint({
        itemId: bound.itineraryItemId,
        status: context?.status,
        commitment,
        checkedFor: meetingCheckedFor.current,
        requestedFor: meetingRequestedFor.current,
      })
    )
      resolveMeetingPoint(bound.itineraryItemId);
  }, [opportunity?.id, context?.status, commitment?.itineraryItemId, contextLoading]);
  const [hoursOpen, setHoursOpen] = useState(null);
  const [hoursStatus, setHoursStatus] = useState({ zone: '', failed: false });
  const savedHoursZone = hoursStatus.zone;
  async function hoursSaved(hours, version) {
    const savingTrip = tripId,
      savingTraveler = userId,
      savingDay = selectedDay;
    const savedWindow = selectedWindow.current,
      savedOpportunity = opportunity,
      kept = { explicitOrigin, observation, originName, selectedPlaceTimezone, latitude, longitude },
      dayWaitedForZone = Boolean(
        schedule?.opportunities.some(
          item => windowCalendarDate(item) === savingDay && item.status === 'CALENDAR_NEEDS_TIMEZONE'
        )
      );
    const current = () =>
      membersTrip.current === savingTrip && travelerRef.current === savingTraveler && calendarSelection.current.day === savingDay;
    setSchedule(previous => (previous ? { ...previous, hours, hoursVersion: version } : previous));
    if (selectedDay) dayExplicit.current = true;
    clearSelectedWindow();
    autoSelected.current = true;
    const refreshed = await loadOpportunities(false, null, true);
    if (!current()) return refreshed;
    if (refreshed) {
      setError('');
      const sameWindow = savedWindow && findEquivalentWindow(refreshed.opportunities, savedOpportunity, windowCalendarDate);
      // A day that waited for its zone now has windows: pick the first (never choose a window otherwise).
      const usable = refreshed.opportunities.find(item => windowCalendarDate(item) === savingDay && selectableWindow(item));
      const next = (kept.explicitOrigin && kept.observation && sameWindow) || (dayWaitedForZone ? usable : null);
      if (next) {
        chooseOpportunity(next, false, false, null, true);
        previewAllowed.current = false;
      }
    }
    restoreStartingPoint(kept);
    return refreshed;
  }
  const tripDays = [];
  if (schedule?.tripStart && schedule?.tripEnd)
    for (
      let date = schedule.tripStart;
      date <= schedule.tripEnd;
      date = new Date(Date.parse(`${date}T12:00:00Z`) + 86400000).toISOString().slice(0, 10)
    )
      tripDays.push(date);
  for (const item of schedule?.opportunities || []) {
    const date = windowCalendarDate(item);
    if (date && !tripDays.includes(date)) tripDays.push(date);
  }
  tripDays.sort();
  const dayCommitment = nextCalendarCommitment(scheduleContext, schedule?.opportunities, selectedDay);
  const openEnded = workflow === 'OPEN_ENDED';
  const endpointEvidence = opportunity?.before?.endingEvidence;
  const freshDevice = location =>
    location?.source === 'DEVICE' &&
    Number.isFinite(Date.parse(location.observedAt)) &&
    Date.parse(location.observedAt) >= Date.now() - 300000 &&
    Date.parse(location.observedAt) <= Date.now() + 60000 &&
    location.accuracyMeters != null &&
    location.accuracyMeters <= 500;
  const trustedUnderway =
    !openEnded &&
    opportunity?.before &&
    Date.parse(opportunity.earliestStart) <= Date.now() + 5000 &&
    Date.parse(opportunity.before.end) < Date.now() - 5000 &&
    (freshDevice(observation) || freshDevice(endingLocation));
  const endpointConfirmed = Boolean(endpointEvidence?.confirmed);
  const endpointReady = freshObservation(endingLocation) && endingLocation.source !== 'DEVICE';
  const endpointIdentityKnown = endpointConfirmed && validPlaceId(endpointEvidence?.placeId);
  const selectedOriginPlaceId = validPlaceId(explicitOrigin?.id)
    ? explicitOrigin.id
    : !explicitOrigin && observation?.source !== 'DEVICE' && endpointIdentityKnown
      ? endpointEvidence.placeId
      : null;
  const currentObservation =
    observation && latitude !== '' && longitude !== ''
      ? { ...observation, coordinates: { latitude: Number(latitude), longitude: Number(longitude) } }
      : null;
  const recoveredObservation = !expired && result?.locationFresh && freshObservation(result.location) ? result.location : null;
  const displayObservation = freshObservation(currentObservation) ? currentObservation : recoveredObservation;
  const originSelected = Boolean(displayObservation || selectedOriginPlaceId);
  function originContext() {
    return { displayObservation, selectedOriginPlaceId, explicitOrigin, echo: placeStartEcho.current };
  }
  function originForPlanning(input = null) {
    return exploreOrigin.originForPlanning(originContext(), input);
  }
  function originForSearch(input = null) {
    return exploreOrigin.originForSearch(originContext(), input);
  }
  function planningContext(input) {
    return exploreOrigin.planningContext(originContext(), input);
  }
  const endpointState = endpointReady
    ? 'ROUTE_READY'
    : endpointResolution === 'RESOLVING' &&
        originLoading &&
        (originPurpose.current === 'ENDPOINT' || originLookupKind.current === 'SAVED_ENDPOINT')
      ? 'RESOLVING'
      : endpointResolution === 'FAILED'
        ? 'RESOLUTION_FAILED'
        : endpointConfirmed
          ? 'CONFIRMED_UNRESOLVED'
          : 'UNCONFIRMED';
  // "I do not know yet" is a complete answer once it has been saved for this booking: there is no place to look up,
  // so it must not block Find forever. Merely showing "unknown" because nothing was answered does not count.
  const savedAnswer = savedEndpointChoice.current;
  const sameBooking = answer => answer?.reservationId === endpointEvidence?.reservationId && answer?.version === endpointEvidence?.version;
  const saidEndIsUnknown = Boolean((savedAnswer?.choice === 'UNKNOWN' && sameBooking(savedAnswer)) || sameBooking(savedUnknownAnswer));
  const endingNotReady = Boolean(
    !openEnded && endpointEvidence?.reservationId && !endpointReady && !endpointIdentityKnown && !trustedUnderway && !saidEndIsUnknown
  );
  const meetingPlaceName = opportunity?.before?.locationName || endpointEvidence?.name;
  const sameAsMeetingLabel = meetingPlaceName ? `Same as ${meetingPlaceName}` : 'Same as the meeting point';
  const sameMeetingEndpoint = endpointChoice === 'SAME_AS_MEETING_POINT';
  const sameMeetingPicker = Boolean(
    sameMeetingEndpoint &&
      !endpointDraft &&
      originPurpose.current === 'ENDPOINT' &&
      endpointPickerChoice.current === 'SAME_AS_MEETING_POINT'
  );
  const endpointRequirement = endpointIdentityKnown
    ? endpointState === 'RESOLUTION_FAILED'
      ? 'We could not find the saved place on the map. Try again, or pick a different match.'
      : 'Ending place saved. Travel times are checked when you search.'
    : sameMeetingEndpoint && endpointConfirmed && endpointState !== 'RESOLVING'
      ? endpointState === 'RESOLUTION_FAILED'
        ? 'We could not find the meeting place on the map. Pick the matching place to plan travel.'
        : 'Pick the matching place on the map so we can work out travel time.'
      : endpointState === 'RESOLVING'
        ? 'Finding where the activity ends on the map…'
        : endpointConfirmed
          ? endpointState === 'RESOLUTION_FAILED'
            ? 'We could not find the ending place on the map. Please choose a matching place.'
            : 'Ending place saved. Pick the matching place on the map to plan travel.'
          : 'Tell us where the activity ends so we can plan travel to your starting point.';
  const sameOriginIdentity = Boolean(endpointIdentityKnown && selectedOriginPlaceId === endpointEvidence.placeId);
  const sameOriginCoordinates =
    endpointReady &&
    freshObservation(currentObservation) &&
    latitude !== '' &&
    longitude !== '' &&
    Number(latitude) === endingLocation.coordinates.latitude &&
    Number(longitude) === endingLocation.coordinates.longitude;
  const repositioningApplicable = Boolean(
    !openEnded && opportunity?.before && originSelected && !(trustedUnderway && observation?.source === 'DEVICE')
  );
  const repositioningNeeded = repositioningApplicable && !sameOriginIdentity && !sameOriginCoordinates;
  const applicableRepositioningMode = repositioningApplicable ? repositioningMode : '';
  const applicableOnwardMode = !openEnded && windowCommitment(opportunity) ? onwardMode : '';
  const journeyOverrides = {
    ...(applicableRepositioningMode ? { repositioningMode: applicableRepositioningMode } : {}),
    ...(applicableOnwardMode ? { onwardMode: applicableOnwardMode } : {}),
  };
  async function checkTravelPreview() {
    previewRequest.current?.abort();
    setWindowPreview(null);
    if (
      endingNotReady ||
      (!startTimeSupported && needsAdjustedStart) ||
      openEnded ||
      !opportunity ||
      !selectableWindow(opportunity) ||
      !originSelected ||
      (windowCommitment(opportunity) &&
        (context?.status !== 'READY' ||
          context?.next?.itineraryItemId !== windowCommitment(opportunity).itineraryItemId ||
          !context?.next?.destination))
    )
      return;
    const controller = new AbortController();
    previewRequest.current = controller;
    setWindowPreview({ status: 'LOADING', warnings: [] });
    const selected = opportunity,
      version = requestVersion.current;
    try {
      const inputs = {
        userId: Number(userId),
        startContext: {
          precedingItemId: selected.before?.itineraryItemId || null,
          endpointReference: selected.before?.endingEvidence
            ? {
                reservationId: selected.before.endingEvidence.reservationId,
                placeId: selected.before.endingEvidence.placeId,
                version: selected.before.endingEvidence.version,
              }
            : null,
          endingLocation,
          delayMinutes: 0,
          requestedAt: null,
        },
        ...originForPlanning(),
        mode,
        ...journeyOverrides,
        workflow: 'COMMITMENT_AWARE',
        opportunity: { id: selected.id, revision: schedule.revision, completedAt: {}, expectedEnds: endEstimates },
        commitmentOverride:
          windowCommitment(selected) && placeId
            ? {
                itineraryItemId: windowCommitment(selected).itineraryItemId,
                placeId,
                arrivalLeadMinutes: lead === '' ? null : Number(lead),
              }
            : null,
        timeZoneClarifications: Object.entries(timeZoneClarifications).map(([id, timeZone]) => ({ itineraryItemId: Number(id), timeZone })),
      };
      const response = await apiFetch(`/api/trips/${tripId}/explore/window-preview`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify(inputs),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(problemMessage(data, 'Travel preview unavailable.'));
      if (!controller.signal.aborted && previewRequest.current === controller && version === requestVersion.current) {
        verifyModes(data.journeyModes, inputs);
        setWindowPreview(data);
      }
    } catch (failure) {
      if (!controller.signal.aborted && previewRequest.current === controller && version === requestVersion.current)
        setWindowPreview({ status: 'PROVISIONAL', warnings: [failure.message] });
    }
  }
  useEffect(() => {
    previewRequest.current?.abort();
    setWindowPreview(null);
    // Restored identities may be resolved only by an explicit planning action, never this effect.
    if (!previewAllowed.current || !freshObservation(currentObservation) || (!endpointReady && endpointIdentityKnown && !trustedUnderway))
      return;
    if (observation.source === 'DEVICE' && Date.parse(opportunity?.earliestStart) > Date.now() + 300000) return;
    checkTravelPreview();
    return () => previewRequest.current?.abort();
  }, [
    applicableRepositioningMode,
    applicableOnwardMode,
    endingNotReady,
    opportunity?.id,
    schedule?.revision,
    latitude,
    longitude,
    observation?.observedAt,
    mode,
    context?.status,
    context?.next?.itineraryItemId,
    context?.next?.destination?.latitude,
    context?.next?.destination?.longitude,
    placeId,
    lead,
    workflow,
    endingLocation,
    startTimeSupported,
  ]);
  function inspectableWindow(item) {
    return (
      !windowTooShort(item) && (
      selectableWindow(item) ||
      Boolean(item.localLatestEnd && (item.localEarliestStart || item.before?.localStart)) ||
      Boolean(item.before && !item.before.localEnd && item.latestEnd))
    );
  }
  function selectableWindow(item) {
    return (
      !windowTooShort(item) &&
      ['NEEDS_ROUTE_EVALUATION', 'ESTIMATED_AVAILABILITY', 'READY'].includes(item.status) &&
      item.earliestStart &&
      item.latestEnd &&
      new Date(item.latestEnd).getTime() > new Date(item.earliestStart).getTime()
    );
  }
  function selectAutomaticDay(data, initialContext = null) {
    dayExplicit.current = false;
    previewAllowed.current = false;
    const first =
      data.opportunities.find(item => selectableWindow(item) && Date.parse(item.latestEnd) > Date.now()) ||
      data.opportunities.find(inspectableWindow);
    const date =
      automaticTripDay(data, initialContext) ||
      (first ? windowCalendarDate(first) : initialContext?.next?.scheduledLocalStart?.slice(0, 10) || data.tripStart);
    const next =
      data.opportunities.find(item => windowCalendarDate(item) === date && selectableWindow(item)) ||
      data.opportunities.find(item => windowCalendarDate(item) === date && inspectableWindow(item));
    if (selectedWindow.current !== next?.id) {
      clearSelectedWindow();
      if (next) chooseOpportunity(next, false, false, initialContext, true);
    }
    setSelectedDay(date);
    previewAllowed.current = false;
  }
  function restoreExploreSelections(saved, data, initialContext = null) {
    previewAllowed.current = false;
    const validMode = value => ['WALK', 'DRIVE', 'TRANSIT'].includes(value);
    dayExplicit.current = saved.dayExplicit !== false; // Legacy dates have unknown intent: preserve them conservatively.
    const today = automaticTripDay(data, initialContext);
    const advancing = !dayExplicit.current && today && saved.selectedDay !== today;
    const window = data.opportunities.find(item => item.id === saved.windowId);
    const unchanged =
      window &&
      selectableWindow(window) &&
      Date.parse(window.latestEnd) > Date.now() &&
      data.revision === saved.revision &&
      matchesWindowSelectionContext(saved, window) &&
      (!dayExplicit.current || windowCalendarDate(window) === saved.selectedDay) &&
      (!advancing || windowCalendarDate(window) === today);
    // Open-ended mode is never restored on a reload: the page opens on the traveller's schedule.
    if (unchanged) chooseOpportunity(window, false, true, initialContext);
    else if (advancing) selectAutomaticDay(data, initialContext);
    else {
      clearSelectedWindow();
      setWorkflow('COMMITMENT_AWARE');
      if (saved.windowId) setError('Saved availability changed. Choose a current window and confirm your starting point.');
    }
    if (
      !unchanged &&
      !advancing &&
      typeof saved.selectedDay === 'string' &&
      ((data.tripStart && data.tripEnd && saved.selectedDay >= data.tripStart && saved.selectedDay <= data.tripEnd) ||
        data.opportunities.some(item => windowCalendarDate(item) === saved.selectedDay))
    )
      setSelectedDay(saved.selectedDay);
    if (validMode(saved.mode)) setMode(saved.mode);
    if (validMode(saved.repositioningMode)) setRepositioningMode(saved.repositioningMode);
    if (validMode(saved.onwardMode)) setOnwardMode(saved.onwardMode);
    if (['ANYTHING', 'CULTURE', 'FOOD', 'SHOPPING', 'OUTDOORS', 'SIGHTSEEING', 'RELAXATION', 'ENTERTAINMENT'].includes(saved.preference))
      setPreference(saved.preference);
    if (
      saved.preference === 'SHOPPING' &&
      ['', 'MALLS', 'LOCAL_MARKETS', 'FASHION', 'ELECTRONICS', 'BOOKS_STATIONERY'].includes(saved.intent)
    )
      setIntent(saved.intent);
    if (
      unchanged &&
      typeof saved.requestedStart === 'string' &&
      /^([01]\d|2[0-3]):[0-5]\d$/.test(saved.requestedStart)
    )
      setRequestedStart(saved.requestedStart);
    const origin = saved.explicitOrigin;
    if (unchanged && typeof origin?.name === 'string' && typeof origin.id === 'string' && validPlaceId(origin.id)) {
      const choice = {
        id: origin.id,
        name: origin.name.slice(0, 200),
        address: typeof origin.address === 'string' ? origin.address.slice(0, 500) : '',
        coordinates: origin.coordinates,
      };
      setStartPoint({
        explicitOrigin: choice,
        originName: choice.name,
        latitude: choice.coordinates ? String(choice.coordinates.latitude) : '',
        longitude: choice.coordinates ? String(choice.coordinates.longitude) : '',
      });
      setOriginQuery([choice.name, choice.address].filter(Boolean).join(', ').slice(0, 160));
      originLookupKind.current = 'MANUAL';
      setOriginChoices([]);
      setOriginSelection('');
      setOriginStatus('Starting place selected. Fresh geographic and travel evidence will be checked when you plan.');
      fillStartContext(choice.id);
    }
    // Local preferences are not fresh device/provider evidence. Restoring never dispatches paid planning work.
    setStartPoint({ observation: null });
    setWindowPreview(null);
  }
  function selectWindow(item, date = null) {
    dayExplicit.current = true;
    previewAllowed.current = true;
    if (date !== null) {
      clearSelectedWindow();
      setSelectedDay(date);
    }
    chooseOpportunity(item, false, false, date !== null ? scheduleContext : null, date !== null);
    previewAllowed.current = date === null;
  }
  function keepingStartingPoint(change) {
    const kept = startPoint;
    change();
    restoreStartingPoint(kept);
  }
  function restoreStartingPoint(kept) {
    const restore = startingPointToRestore(kept);
    if (!restore) return;
    setStartPoint(restore);
  }
  function exploreWithoutTimeLimit() {
    keepingStartingPoint(() => {
      clearSelectedWindow();
      setWorkflow('OPEN_ENDED');
    });
  }
  function backToSchedule() {
    keepingStartingPoint(() => {
      clearSelectedWindow();
      setWorkflow('AUTO');
      setScenarioLead('');
      if (schedule) selectAutomaticDay(schedule, scheduleContext);
      loadContext();
    });
  }
  function clearSelectedWindow() {
    setEndpointFeedback(null);
    previewAllowed.current = false;
    setStartPoint({ explicitOrigin: null, selectedPlaceTimezone: null });
    setEndpointDraft(null);
    setEndpointSaving(false);
    endpointPickerChoice.current = null;
    restPlanner.current?.clearPlace();
    setRepositioningMode('');
    setOnwardMode('');
    invalidateRecommendations();
    selectedWindow.current = null;
    setOpportunity(null);
    setEndpointResolution('IDLE');
    setEndingLocation(null);
    setEndingName('');
    setRequestedStart('');
    search.reset();
    setStartPoint({ originName: '', observation: null, latitude: '', longitude: '' });
    previewRequest.current?.abort();
    setWindowPreview(null);
    contextRequest.current?.abort();
    contextRequest.current = null;
    setContextLoading(false);
    setContext(null);
    setCommitment(null);
    meeting.reset();
    setDestinationLat('');
    setDestinationLng('');
    setLead('');
    setZone('');
  }
  function chooseOpportunity(item, forceContext = false, restoring = false, initialContext = null, passive = false) {
    if (!item) {
      clearSelectedWindow();
      return;
    }
    if (!inspectableWindow(item)) return;
    if (selectedWindow.current !== item.id) {
      setEndpointFeedback(null);
      restPlanner.current?.clearPlace();
      setRepositioningMode('');
      setOnwardMode('');
    }
    setStartPoint({ explicitOrigin: null, selectedPlaceTimezone: null });
    setEndpointDraft(null);
    setEndpointSaving(false);
    setEndpointResolution('IDLE');
    setEndingName('');
    originPurpose.current = 'ORIGIN';
    endpointPickerChoice.current = null;
    selectedWindow.current = item.id;
    setSelectedDay(windowCalendarDate(item));
    const sameCommitment =
      !forceContext &&
      opportunity?.id === item.id &&
      windowCommitment(item) &&
      commitment?.itineraryItemId === windowCommitment(item).itineraryItemId &&
      commitment?.scheduledLocalStart === windowCommitment(item).localStart;
    const previousPoint =
      !item.before?.flight && item.before?.itineraryItemId === commitment?.itineraryItemId ? commitment?.destination : null;
    invalidateRecommendations();
    previewRequest.current?.abort();
    setWindowPreview(null);
    setWorkflow('COMMITMENT_AWARE');
    setOpportunity(item);
    setDepartureZone(item.timeZone || '');
    setScenarioDeparture('');
    const point = item.before && !item.before.flight ? item.suggestedOrigin || item.before.coordinates || previousPoint : null;
    setEndingLocation(
      point && !item.before?.originRequiresConfirmation
        ? { coordinates: point, ...selectedObservation() }
        : null
    );
    setRequestedStart('');
    setStartPoint({
      originName: point && item.before ? item.before.locationName || item.before.title : item.before?.endingEvidence?.name || '',
      latitude: point ? String(point.latitude) : '',
      longitude: point ? String(point.longitude) : '',
      observation:
        point && !item.before?.originRequiresConfirmation ? selectedObservation() : null,
    });
    search.seed(item, point);
    const remembered = point ? null : rememberedOrigins.current.get(item.id);
    if (remembered) {
      setStartPoint({
        explicitOrigin: remembered.explicitOrigin,
        latitude: String(remembered.explicitOrigin.coordinates.latitude),
        longitude: String(remembered.explicitOrigin.coordinates.longitude),
        observation: remembered.observation,
        originName: remembered.name,
        selectedPlaceTimezone: remembered.zone,
      });
      originLookupKind.current = 'MANUAL';
      setOriginStatus('Starting place selected. Fresh geographic and travel evidence will be checked when you plan.');
    } else if (!point && !item.before) restoreRememberedStart(item.id);
    if (!sameCommitment) {
      meetingRequestedFor.current = null;
      contextRequest.current?.abort();
      contextRequest.current = null;
      setContextLoading(false);
      meeting.reset();
      setLead('');
      setDestinationLat('');
      setDestinationLng('');
      setZone('');
    }
    if (!windowCommitment(item)) {
      setCommitment(null);
      setContext({ status: 'WINDOW_WITHOUT_NEXT_COMMITMENT', next: null, warnings: [], destinationChoices: [] });
    } else if (!sameCommitment || context?.status !== 'READY') {
      const bound = windowCommitment(item);
      setCommitment({
        itineraryItemId: bound.itineraryItemId,
        title: bound.title,
        scheduledLocalStart: bound.localStart,
        timeZone: bound.timeZone,
        startsAt: bound.start,
        requiredArrivalAt: item.latestEnd,
        destination: bound.coordinates,
        timezoneSource: bound.timezoneSource,
        arrivalPolicy: 'EXISTING_PLANNING_POLICY',
      });
      if (restoring || initialContext || passive) {
        const matching = initialContext?.next?.itineraryItemId === bound.itineraryItemId;
        setContext(
          matching ? initialContext : { status: 'CONTEXT_LOOKUP_REQUIRED', next: null, warnings: [], destinationChoices: [] }
        );
        if (matching) {
          setCommitment(initialContext.next);
          setDestinationChoices(initialContext.destinationChoices || []);
          if (initialContext.status === 'READY') meetingCheckedFor.current = bound.itineraryItemId;
        }
        if (!(matching && initialContext.status === 'READY')) resolveMeetingPoint(bound.itineraryItemId);
      } else resolveMeetingPoint(bound.itineraryItemId);
    }
    const genuinelyNow =
      !item.before &&
      item.earliestStart &&
      new Date(item.earliestStart).getTime() <= Date.now() + 5000 &&
      new Date(item.latestEnd).getTime() > Date.now();
    if (restoring) setStartPoint({ observation: null });
    if (restoring || passive) {
      if (!item.before || item.before.flight) setOriginStatus('Choose the planned starting point for this future window.');
      return;
    }
    if (genuinelyNow) locate(false);
    else if (item.before && !point && !item.before.flight && !item.before.endingEvidence?.reservationId) resolveStartingVenue(item);
    else if (!item.before || item.before.flight) setOriginStatus('Choose the planned starting point for this future window.');
  }
  async function rememberItemZone(itemId, zoneName) {
    const name = (zoneName || '').trim();
    if (!itemId || !name) return;
    try {
      await saveItemZone(tripId, itemId, name);
      onItineraryChanged?.();
    } catch {
    }
  }
  async function confirmCommitment() {
    previewAllowed.current = true;
    invalidateRecommendations();
    contextRequest.current?.abort();
    const controller = new AbortController();
    contextRequest.current = controller;
    const version = requestVersion.current;
    setContextLoading(true);
    try {
      if ((destinationLat === '') !== (destinationLng === '')) throw new Error('Enter both meeting-point coordinates.');
      if (zone.trim()) {
        try {
          new Intl.DateTimeFormat('en', { timeZone: zone.trim() }).format();
        } catch {
          throw new Error('Choose a valid IANA timezone in the form Area/City.');
        }
      }
      const response = await apiFetch(`/api/trips/${tripId}/explore/context`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({
          userId: Number(userId),
          selection: {
            itineraryItemId: commitment.itineraryItemId,
            destination: destinationLat === '' ? null : { latitude: Number(destinationLat), longitude: Number(destinationLng) },
            timeZone: zone.trim() || null,
            placeId: placeId || null,
            arrivalLeadMinutes: lead === '' ? null : Number(lead),
          },
          timeZoneClarifications,
        }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to confirm commitment details.'));
      if (!commitment?.timeZone && zone.trim() && data.next?.timeZone) await rememberItemZone(data.next.itineraryItemId, zone);
      if (
        data.next?.timeZone &&
        data.next?.startsAt &&
        schedule?.opportunities.some(
          item => windowCommitment(item)?.itineraryItemId === data.next.itineraryItemId && !windowCommitment(item).timeZone
        )
      ) {
        const resolvedClarifications = { ...timeZoneClarifications, [data.next.itineraryItemId]: data.next.timeZone };
        const scheduleResponse = await apiFetch(`/api/trips/${tripId}/explore/opportunities`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          signal: controller.signal,
          body: JSON.stringify({
            userId: Number(userId),
            timeZoneClarifications: resolvedClarifications,
            expectedEnds: endEstimates,
            completedAt: {},
          }),
        });
        const updated = await scheduleResponse.json();
        if (!scheduleResponse.ok) throw new Error(problemMessage(updated, 'Unable to refresh the clarified window.'));
        const selected = opportunity ? updated.opportunities.find(item => item.id === opportunity.id) : null;
        if (
          opportunity &&
          (!selected ||
            windowCommitment(selected)?.localStart !== data.next.scheduledLocalStart ||
            windowCommitment(selected)?.timeZone !== data.next.timeZone)
        )
          throw new Error('The selected schedule changed. Refresh and select your window again.');
        if (!controller.signal.aborted && version === requestVersion.current) {
          scheduleRevision.current = updated.revision;
          setSchedule(updated);
          setOpportunity(selected);
          setTimeZoneClarifications(resolvedClarifications);
        }
      }
      if (!controller.signal.aborted && version === requestVersion.current) {
        setContext(data);
        setCommitment(data.next);
        setDestinationChoices(data.destinationChoices?.length ? data.destinationChoices : placeId ? destinationChoices : []);
        if (data.status === 'READY') {
          setMeetingLookupStatus('CONFIRMED');
          setMeetingLookupMessage('Meeting point confirmed.');
        } else if (placeId) {
          setMeetingLookupStatus('ERROR');
          setMeetingLookupMessage('This result could not be confirmed. Choose another matching place or review the resolution details.');
        }
      }
    } catch (failure) {
      if (!controller.signal.aborted && version === requestVersion.current) setError(failure.message);
    } finally {
      if (contextRequest.current === controller) {
        setContextLoading(false);
        contextRequest.current = null;
      }
    }
  }
  function baselineOnly(current) {
    return current
      ? {
          ...current,
          alternatives: [current.alternatives[0]],
          comparisons: current.comparisons.filter(item => item.scenarioIndex === 0),
          destinationComparisons: current.destinationComparisons.filter(item => item.scenarioIndex === 0),
        }
      : null;
  }
  function changeScenario(setter, value, retainBaseline = true) {
    requestVersion.current++;
    comparisonRequest.current?.abort();
    comparisonRequest.current = null;
    setComparison(current => (retainBaseline ? baselineOnly(current) : null));
    setBusy(false);
    setter(value);
  }
  async function compare(includeAlternative = false) {
    if (!searchInputs || !compareIds.length || busy || expired || staleMessage) return;
    comparisonRequest.current?.abort();
    const controller = new AbortController();
    comparisonRequest.current = controller;
    const version = ++requestVersion.current;
    setBusy(true);
    setError('');
    setComparison(baselineOnly);
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      const originalDeparture =
        searchInputs.departureAt ||
        result.feasible[0]?.outbound?.departureAt ||
        result.conditional[0]?.outbound?.departureAt ||
        result.openEnded?.[0]?.outbound?.departureAt ||
        result.assessedAt;
      const base = new Date(originalDeparture).getTime() < Date.now() ? new Date(Date.now() + 5000).toISOString() : originalDeparture;
      const adjusted =
        includeAlternative && scenarioDeparture
          ? localInstant(scenarioDeparture, result.nextCommitment?.timeZone || scenarioZone.trim() || departureZone.trim())
          : new Date(new Date(base).getTime() + Number(delay || 0) * 60000).toISOString();
      const response = await apiFetch(`/api/trips/${tripId}/explore/scenarios`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({
          context: {
            ...planningContext(searchInputs),
            commitmentOverride:
              result.contextStatus === 'OPEN_ENDED'
                ? null
                : searchInputs.commitmentOverride ||
                  (result.nextCommitment ? { itineraryItemId: result.nextCommitment.itineraryItemId } : null),
          },
          placeIds: compareIds,
          scenarios: [
            {
              name: base === originalDeparture ? 'Original plan' : 'Original inputs, refreshed departure',
              mode: searchInputs.mode,
              departureAt: base,
              minimumVisitMinutes: searchInputs.minimumVisitMinutes,
              arrivalLeadMinutes: result.nextCommitment?.arrivalLeadMinutes ?? null,
            },
            ...(includeAlternative
              ? [
                  {
                    name: 'What-if',
                    mode: scenarioMode || searchInputs.mode,
                    departureAt: adjusted,
                    minimumVisitMinutes: scenarioMinimum === '' ? searchInputs.minimumVisitMinutes : Number(scenarioMinimum),
                    arrivalLeadMinutes: !result.nextCommitment
                      ? null
                      : scenarioLead === ''
                        ? (result.nextCommitment?.arrivalLeadMinutes ?? null)
                        : Number(scenarioLead),
                  },
                ]
              : []),
          ],
        }),
      });
      const data = await response.json();
      if (version !== requestVersion.current) return;
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to compare scenarios.'));
      if (!Array.isArray(data.destinationComparisons) || !data.alternatives.every(item => Array.isArray(item.facts)))
        throw new Error('The running backend does not yet support structured comparisons. Rebuild it before comparing.');
      data.alternatives.forEach(alternative =>
        verifyModes(alternative.inputs.journeyModes, { ...searchInputs, mode: alternative.inputs.mode })
      );
      setComparison(data);
    } catch (failure) {
      if (version === requestVersion.current)
        setError(failure.name === 'AbortError' ? 'Comparison timed out or was cancelled.' : failure.message);
    } finally {
      clearTimeout(timer);
      if (version === requestVersion.current) {
        setBusy(false);
        comparisonRequest.current = null;
      }
    }
  }
  useEffect(() => {
    setExpired(false);
    if (!result?.expiresAt) return;
    const timer = setTimeout(() => setExpired(true), Math.max(0, new Date(result.expiresAt).getTime() - Date.now()));
    return () => clearTimeout(timer);
  }, [result]);

  function invalidateRecommendations(keepResults = false) {
    requestVersion.current++;
    previewRequest.current?.abort();
    previewRequest.current = null;
    setWindowPreview(current => (current?.status === 'LOADING' ? null : current));
    restPlanner.current?.invalidate();
    request.current?.abort();
    comparisonRequest.current?.abort();
    comparisonRequest.current = null;
    setComparison(null);
    setCompareIds([]);
    request.current = null;
    setBusy(false);
    setLocating(false);
    setSearchFailure('');
    setError('');
    if (keepResults) return;
    setSearchInputs(null);
    setResult(null);
    setExpired(false);
    setStaleMessage('');
  }
  // Results on screen are kept but marked out of date, so chosen places and typed times survive until the next search.
  function changeJourneyMode(setter, value) {
    previewAllowed.current = true;
    previewRequest.current?.abort();
    setWindowPreview(null);
    const keep = Boolean(result && searchInputs?.opportunity);
    invalidateRecommendations(keep);
    if (keep) setStaleMessage('Travel mode changed - search again to update travel times.');
    setter(value);
  }
  function changeInput(setter, value) {
    invalidateRecommendations();
    setter(value);
  }
  const settings = { preference, intent, mode, repositioningMode, onwardMode, minimum, lead };
  function changeSettings(patch) {
    const setters = { preference: setPreference, intent: setIntent, minimum: setMinimum, lead: setLead };
    invalidateRecommendations();
    Object.entries(patch).forEach(([name, value]) => setters[name](value));
  }
  useEffect(
    () => () => {
      originRequest.current?.abort();
    },
    [tripId, userId]
  );
  function clearArrivalContext() {
    previewAllowed.current = false;
    setStartPoint({ explicitOrigin: null, selectedPlaceTimezone: null });
    setEndpointDraft(null);
    setEndpointSaving(false);
    setEndpointFeedback(null);
    endpointPickerChoice.current = null;
    search.reset();
    setStartPoint({ originName: '' });
    meeting.reset();
    contextRequest.current?.abort();
    contextRequest.current = null;
    setContext(null);
    setContextLoading(false);
    scheduleRequest.current?.abort();
    setScheduleContext(null);
    setAvailabilityFailed(false);
    dayExplicit.current = false;
    setStartTimeSupported(false);
    setEndingLocation(null);
    setRequestedStart('');
    setSchedule(null);
    setSelectedDay('');
    autoSelected.current = false;
    selectedWindow.current = null;
    scheduleRevision.current = null;
    setOpportunity(null);
    setEndEstimates({});
    previewRequest.current?.abort();
    setWindowPreview(null);
    setWorkflow('AUTO');
    setScenarioDeparture('');
    setScenarioZone('');
    setCommitment(null);
    setDestinationLat('');
    setDestinationLng('');
    setLead('');
    setZone('');
    setTimeZoneClarifications({});
  }
  function clarifyTimezone(value) {
    changeInput(setZone, value);
    if (!commitment) return;
    setTimeZoneClarifications(current => {
      const updated = { ...current };
      if (value.trim()) updated[commitment.itineraryItemId] = value.trim();
      else delete updated[commitment.itineraryItemId];
      return updated;
    });
  }
  function locate(allowPreview = true) {
    previewAllowed.current = allowPreview;
    setStartPoint({ explicitOrigin: null, selectedPlaceTimezone: null });
    originRequest.current?.abort();
    originRequest.current = null;
    setOriginLoading(false);
    setOriginSelection('');
    invalidateRecommendations();
    const version = requestVersion.current;
    if (!navigator.geolocation) {
      setError('Device location is unavailable. Select a starting place by name or address.');
      return;
    }
    setLocating(true);
    navigator.geolocation.getCurrentPosition(
      position => {
        if (version !== requestVersion.current) return;
        invalidateRecommendations();
        setLocating(false);
        if (opportunity?.before && new Date(opportunity.earliestStart).getTime() <= Date.now())
          setEndingLocation({
            coordinates: { latitude: position.coords.latitude, longitude: position.coords.longitude },
            source: 'DEVICE',
            observedAt: new Date(position.timestamp).toISOString(),
            accuracyMeters: position.coords.accuracy,
          });
        setStartPoint({
          latitude: String(position.coords.latitude),
          longitude: String(position.coords.longitude),
          originName: 'Current device location',
          observation: {
            source: 'DEVICE',
            observedAt: new Date(position.timestamp).toISOString(),
            accuracyMeters: position.coords.accuracy,
          },
        });
      },
      failure => {
        if (version === requestVersion.current) {
          setLocating(false);
          setError(`Location unavailable: ${failure.message}`);
        }
      },
      { maximumAge: 0, timeout: 10000, enableHighAccuracy: true }
    );
  }
  async function explore(event, more = false, skipPreferences = withoutPreferences) {
    event.preventDefault();
    if (request.current || contextLoading) return;
    contextRequest.current?.abort();
    previewRequest.current?.abort();
    const { prior, priorInputs } = continuationBase({
      more,
      result,
      searchInputs,
      windowStart: opportunity?.earliestStart || null,
    });
    const sameStart = Boolean(prior);
    invalidateRecommendations();
    setBusy(true);
    const version = requestVersion.current;
    const controller = new AbortController();
    request.current = controller;
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      if (modeRefused) throw new Error(modeRefused);
      if (needsAdjustedStart && !startTimeSupported)
        throw new Error('The updated backend is required to calculate travel to your starting point and delays.');
      if (!validRequestedStart) throw new Error(requestedStartError);
      if (!openEnded && !opportunity) throw new Error('Select an available detected window before searching.');
      if (commitmentNotReady) throw new Error('Confirm the next activity’s meeting point before finding places.');
      if (endingNotReady) throw new Error(endpointRequirement);
      if (!originSelected) throw new Error('Select a starting place or refresh your current location before planning.');
      if (!openEnded && (destinationLat === '') !== (destinationLng === ''))
        throw new Error('Supply both commitment destination coordinates.');
      if (!openEnded && (destinationLat !== '' || lead !== '' || placeId !== '' || zone !== '') && !commitment)
        throw new Error('Find the next commitment first, then supply its arrival context.');
      const inputs = buildExploreRequest({
        trip: {
          userId, workflow, openEnded, selectedDay, schedule, opportunity, endingLocation, requestedStartInstant, endEstimates,
          timeZoneClarifications,
        },
        settings: { mode, journeyOverrides, preference, intent, minimum },
        arrival: { commitment, destinationLat, destinationLng, zone, lead, placeId },
        originForSearch,
        prior,
        priorInputs,
      });
      const response = await apiFetch(`/api/trips/${tripId}/explore${skipPreferences ? '?usePreferences=false' : ''}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify(inputs),
      });
      const data = await response.json();
      if (version !== requestVersion.current) return;
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to explore.'));
      verifyModes(data.journeyModes, inputs);
      if (data.nextCommitment?.itineraryItemId !== commitment?.itineraryItemId) {
        setDestinationLat('');
        setDestinationLng('');
        setLead('');
        setZone(timeZoneClarifications[data.nextCommitment?.itineraryItemId] || '');
        setPlaceId('');
      }
      setDestinationChoices(
        data.destinationChoices?.length
          ? data.destinationChoices
          : data.nextCommitment?.itineraryItemId === commitment?.itineraryItemId && placeId
            ? destinationChoices
            : []
      );
      setCommitment(data.nextCommitment || null);
      if (data.contextStatus !== 'OPEN_ENDED')
        setContext({ next: data.nextCommitment, status: data.contextStatus, warnings: data.warnings });
      if (needsAdjustedStart && !data.explorationStart)
        throw new Error('The backend did not verify the adjusted exploration start. No recommendations were accepted.');
      if (validPlaceId(inputs.originPlaceId) && data.location?.coordinates)
        placeStartEcho.current = { id: inputs.originPlaceId, coordinates: data.location.coordinates };
      const resolvedInputs =
        data.locationFresh && freshObservation(data.location) ? planningContext({ ...inputs, location: data.location }) : inputs;
      setSearchInputs({
        ...resolvedInputs,
        departureAt: data.explorationStart?.explorationAt || inputs.departureAt,
        workflow: data.contextStatus === 'OPEN_ENDED' ? 'OPEN_ENDED' : inputs.workflow,
      });
      const sameEvaluationStart =
        prior && sameModes(effectiveModes(inputs), effectiveModes(priorInputs)) && sameStartForMore({ prior, data, priorInputs });
      setResult(
        sameEvaluationStart &&
          prior.contextStatus === data.contextStatus &&
          JSON.stringify(prior.nextCommitment) === JSON.stringify(data.nextCommitment)
          ? {
              ...data,
              feasible: [...prior.feasible, ...data.feasible].filter((c, i, all) => all.findIndex(p => p.place.id === c.place.id) === i),
              openEnded: [...(prior.openEnded || []), ...(data.openEnded || [])].filter(
                (c, i, all) => all.findIndex(p => p.place.id === c.place.id) === i
              ),
              conditional: [...prior.conditional, ...data.conditional].filter(
                (c, i, all) => all.findIndex(p => p.place.id === c.place.id) === i
              ),
              warnings: [
                ...data.warnings,
                'Earlier choices retain their original assessment times and earliest expiry; refresh the full search before acting.',
              ],
              excludedCount: prior.excludedCount + data.excludedCount,
              expiresAt: prior.expiresAt < data.expiresAt ? prior.expiresAt : data.expiresAt,
            }
          : more && !sameStart
            ? {
                ...data,
                warnings: [
                  ...data.warnings,
                  'Your earlier start time has passed. These are freshly evaluated choices; earlier results were not combined.',
                ],
              }
            : more && prior
              ? {
                  ...data,
                  warnings: [
                    ...data.warnings,
                    'The exploration timing or commitment changed. Earlier results were not combined with these choices.',
                  ],
                }
              : data
      );
    } catch (failure) {
      if (version === requestVersion.current) {
        if (prior) {
          setResult(prior);
          setSearchInputs(priorInputs);
        }
        const message = failure.name === 'AbortError' ? 'Explore request timed out or was cancelled.' : failure.message;
        setError(message);
        setSearchFailure(message);
      }
    } finally {
      clearTimeout(timer);
      if (version === requestVersion.current) {
        setBusy(false);
        request.current = null;
      }
    }
  }
  const commitmentNotReady =
    !openEnded &&
    Boolean(windowCommitment(opportunity)) &&
    (context?.status !== 'READY' ||
      context?.next?.itineraryItemId !== windowCommitment(opportunity).itineraryItemId ||
      !context?.next?.destination);
  const previewFresh = !windowPreview?.expiresAt || Date.parse(windowPreview.expiresAt) > Date.now();
  const startPlan =
    (previewFresh ? windowPreview?.explorationStart : null) ||
    (!expired && Date.parse(result?.expiresAt) > Date.now() ? result?.explorationStart : null);
  const startZone = openEnded ? tripHoursZone(schedule?.hours) || departureZone || Intl.DateTimeFormat().resolvedOptions().timeZone
    : opportunity?.timeZone;
  const earliestStart = startPlan?.status === 'READY' ? startPlan.earliestAt : null;
  const requiredEnd =
    !openEnded && opportunity?.latestEnd && Number.isFinite(Date.parse(opportunity.latestEnd))
      ? new Date(
          Math.min(
            Date.parse(opportunity.latestEnd),
            context?.next?.requiredArrivalAt ? Date.parse(context.next.requiredArrivalAt) : Infinity
          )
        ).toISOString()
      : null;
  const latestStart =
    previewFresh && windowPreview?.status === 'ESTIMATE' && windowPreview.directTravelSeconds != null && requiredEnd
      ? new Date(
          Math.min(
            Date.parse(opportunity.latestEnd),
            context?.next?.requiredArrivalAt
              ? Date.parse(context.next.requiredArrivalAt) - windowPreview.directTravelSeconds * 1000
              : Infinity
          )
        ).toISOString()
      : null;
  let requestedStartInstant = null,
    requestedStartError = '';
  if (requestedStart) {
    try {
      if (!openEnded && (!startZone || !opportunity?.earliestStart || !opportunity?.latestEnd))
        throw new Error('Resolve the selected window’s timezone and timing before choosing a later start.');
      const earliestAllowed = earliestStart || (!openEnded ? opportunity.earliestStart : null);
      const latestAllowed = latestStart || (!openEnded ? opportunity.latestEnd : null);
      const firstDate = localDateTime(earliestAllowed || new Date().toISOString(), startZone).slice(0, 10);
      const lastDate = localDateTime(latestAllowed || new Date().toISOString(), startZone).slice(0, 10);
      let first = null;
      for (let date = firstDate; date <= lastDate; ) {
        const instant = localInstant(`${date}T${requestedStart}`, startZone);
        first ||= instant;
        if (
          (!earliestAllowed || Date.parse(instant) >= Date.parse(earliestAllowed)) &&
          (!latestAllowed || Date.parse(instant) <= Date.parse(latestAllowed))
        ) {
          requestedStartInstant = instant;
          break;
        }
        date = new Date(Date.parse(`${date}T12:00:00Z`) + 86400000).toISOString().slice(0, 10);
      }
      requestedStartInstant ||= first;
      if (!requestedStartInstant) throw new Error('Choose a valid start time within the selected window.');
      if (earliestAllowed && Date.parse(requestedStartInstant) < Date.parse(earliestAllowed))
        throw new Error('That time is earlier than you can reach the starting point.');
      if (
        (latestAllowed && Date.parse(requestedStartInstant) > Date.parse(latestAllowed)) ||
        (requiredEnd && Date.parse(requestedStartInstant) >= Date.parse(requiredEnd))
      )
        throw new Error('That start time leaves insufficient time to reach the next commitment or remain within this window.');
    } catch (failure) {
      requestedStartError = failure.message;
    }
  }
  const validRequestedStart = !requestedStartError;
  const needsAdjustedStart =
    !!requestedStart ||
    (!openEnded &&
      opportunity?.before &&
      (!endingLocation ||
        Number(latitude) !== endingLocation.coordinates.latitude ||
        Number(longitude) !== endingLocation.coordinates.longitude));
  function reasonFindIsOff() {
    if (!endpointDraft && endingNotReady) return endpointRequirement;
    if (commitmentNotReady) return 'Confirm the next activity’s meeting point before finding places.';
    if (!userId) return 'Choose who is exploring first.';
    if (!openEnded && (!opportunity || !selectableWindow(opportunity))) return 'Choose a free-time window first.';
    if (!originSelected) return 'Choose a starting place, or use your current location.';
    if (!validRequestedStart) return requestedStartError;
    if (needsAdjustedStart && !startTimeSupported) return 'Check travel and start time first.';
    if (contextLoading || locating) return 'Just a moment, getting things ready…';
    return '';
  }
  const whyFindIsOff = busy ? '' : reasonFindIsOff();
  const findDisabled =
    endingNotReady ||
    !validRequestedStart ||
    (needsAdjustedStart && !startTimeSupported) ||
    commitmentNotReady ||
    busy ||
    contextLoading ||
    locating ||
    !userId ||
    !originSelected ||
    (!openEnded && (!opportunity || !selectableWindow(opportunity)));
  const chooseSort = choice => { setSortBy(choice); saveSortChoice(choice); };
  const inChosenOrder = list => (sortBy === 'nearest' ? nearestFirst(list) : list);
  const hasRecommendations = result && [...result.feasible, ...result.conditional, ...(result.openEnded || [])].length > 0;
  // Only the status of the selected window's next stop counts, never an older result.
  const boundNext = !openEnded && opportunity ? windowCommitment(opportunity) : null;
  const statusSource = currentContextStatus({ result, context, boundItemId: boundNext?.itineraryItemId ?? null });
  const contextStatus = statusSource.status;
  const contextWarnings = result?.warnings || context?.warnings || [];
  const meetingState = meetingPointState({ status: contextStatus, commitment, lookupStatus: meetingLookupStatus });
  const knownMeetingPoint = meetingState === 'KNOWN';
  const checkingMeetingPoint = meetingState === 'CHECKING';
  const resolutionNeeded =
    !openEnded &&
    !checkingMeetingPoint &&
    contextStatus &&
    !['OPEN_ENDED', 'WINDOW_WITHOUT_NEXT_COMMITMENT', 'READY', 'ARRIVAL_DEADLINE_PASSED', 'NO_FUTURE_COMMITMENT'].includes(contextStatus);
  const showComparisonError = result && !expired && !resolutionNeeded && compareIds.length > 0;
  const modeLabels = { WALK: 'Walking', DRIVE: 'Driving', TRANSIT: 'Transit' };
  function attribution(items) {
    return items.map((item, index) => (
      <span key={index}>
        {index > 0 && ' · '}
        {link(item.uri) ? (
          <a href={link(item.uri)} target="_blank" rel="noreferrer">
            {item.name}
          </a>
        ) : (
          item.name
        )}
      </span>
    ));
  }
  function hidePlace(placeId) {
    const card = rememberHiddenCard(result, placeId);
    if (card) hiddenCards.current.set(placeId, card);
    const keep = list => (list || []).filter(candidate => candidate.place.id !== placeId);
    setResult(current => current && { ...current, feasible: keep(current.feasible), conditional: keep(current.conditional),
      openEnded: keep(current.openEnded) });
    setHiddenIds(ids => new Set(ids).add(placeId));
    setHiddenVersion(version => version + 1);
  }
  function bringBackFromNotes(placeId) {
    setResult(current => current && bringIntoResults(current, placeId));
  }
  function unhidePlace(placeId) {
    setHiddenIds(ids => { const next = new Set(ids); next.delete(placeId); return next; });
    const kept = hiddenCards.current.get(placeId);
    hiddenCards.current.delete(placeId);
    if (!belongsToThisSearch(kept, result)) return false;
    setResult(current => current && putBackHiddenCard(current, kept));
    return true;
  }
  function showWithoutPreferences() {
    setWithoutPreferences(true);
    explore({ preventDefault() {} }, false, true);
  }
  function candidateCard(candidate) {
    const id = candidate.place.id;
    const shownPlaces = [...result.feasible, ...result.conditional, ...(result.openEnded || [])].map(c => c.place);
    return (
      <ExploreRecommendationCard
        key={id}
        candidate={candidate}
        areaHint={areaHints(shownPlaces)[id]}
        openEnded={result.contextStatus === 'OPEN_ENDED'}
        timeZone={result.nextCommitment?.timeZone || opportunity?.timeZone}
        noNextCommitment={result.contextStatus === 'WINDOW_WITHOUT_NEXT_COMMITMENT'}
        minimumVisitMinutes={searchInputs?.minimumVisitMinutes}
        checked={compareIds.includes(id)}
        compareDisabled={busy || (!compareIds.includes(id) && compareIds.length >= 2)}
        onCompare={checked =>
          changeScenario(setCompareIds, checked ? [...compareIds, id] : compareIds.filter(value => value !== id), false)
        }
        time={time}
        attribution={attribution}
        extras={
          <ExploreCardExtras
            tripId={tripId}
            placeId={id}
            fit={result.recommendation?.placeFits?.[id]}
            canAdd={!openEnded && !!searchInputs?.opportunity}
            onHidden={hidePlace}
          />
        }
      />
    );
  }

  function modeOverride(label, value, onChange) {
    return (
      <label className="explore-field">
        {label}
        <select value={value} onChange={event => onChange(event.target.value)}>
          <option value="">Use exploration mode ({modeLabels[mode]})</option>
          {Object.entries(modeLabels).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
      </label>
    );
  }
  function chooseOriginPlace(placeId) {
    const place = originChoices.find(item => item.id === placeId);
    if (endpointDraft) {
      setOriginSelection(place?.coordinates ? place.id : '');
      setError('');
      return;
    }
    if (!place?.coordinates) return;
    if (originPurpose.current === 'ENDPOINT') {
      saveEndingPlace(place, endpointPickerChoice.current);
      return;
    }
    originRequest.current?.abort();
    originRequest.current = null;
    setOriginLoading(false);
    invalidateRecommendations();
    previewRequest.current?.abort();
    setWindowPreview(null);
    if (
      opportunity?.before &&
      !endingLocation &&
      !opportunity.before.endingEvidence?.reservationId &&
      (originLookupKind.current === 'VENUE' || place.id === 'current-starting-point')
    )
      setEndingLocation({
        coordinates: place.coordinates,
        source: 'SELECTED',
        observedAt: new Date().toISOString(),
        accuracyMeters: null,
      });
    previewAllowed.current = true;
    setStartPoint({
      explicitOrigin:
        place.id === 'current-starting-point'
          ? null
          : { id: place.id, name: place.name, address: place.address, coordinates: place.coordinates },
      // This provider result already requests an IANA zone; never infer one from a city or device.
      selectedPlaceTimezone: startContextOf(place, placeTimezone(place.timeZone)),
      latitude: String(place.coordinates.latitude),
      longitude: String(place.coordinates.longitude),
      observation: selectedObservation(),
      originName: place.name,
    });
    setOriginSelection(place.id);
    setOriginStatus(`Starting from ${place.name}.`);
    setChangingOrigin(false);
    setManualOrigin(false);
  }
  function changeOriginQuery(value) {
    originRequest.current?.abort();
    originRequest.current = null;
    setOriginLoading(false);
    originLookupKind.current = 'MANUAL';
    setOriginQuery(value);
    if (endpointDraft || sameMeetingPicker) {
      setOriginSelection('');
      setOriginChoices([]);
    }
    setOriginStatus('');
  }
  function searchAnotherMeetingMatch() {
    setManualOrigin(true);
    setOriginQuery('');
    setOriginChoices([]);
    setOriginStatus('');
  }
  function reconfirmStartingPoint() {
    invalidateRecommendations();
    setStartPoint({ observation: { ...observation, observedAt: new Date().toISOString() } });
  }
  function searchStartByName() {
    // Manual search never starts a device lookup or resolves an itinerary venue first.
    originPurpose.current = 'ORIGIN';
    setChangingOrigin(true);
    setManualOrigin(!manualOrigin);
  }
  const endpointView = {
    evidence: endpointEvidence,
    endingName,
    choice: endpointChoice,
    draft: endpointDraft,
    saving: endpointSaving,
    feedback: endpointFeedback,
    choiceStatus: endpointChoiceStatus,
    confirmed: endpointConfirmed,
    ready: endpointReady,
    state: endpointState,
    sameMeeting: sameMeetingEndpoint,
    sameMeetingPicker,
    sameAsMeetingLabel,
    identityKnown: endpointIdentityKnown,
    notReady: endingNotReady,
    requirement: endpointRequirement,
  };
  const endpointActions = {
    changeChoice: changeEndpointChoice,
    resolve: () =>
      sameMeetingEndpoint && endpointIdentityKnown && endpointState === 'RESOLUTION_FAILED'
        ? resolveSavedEndpoint(opportunity, !originSelected)
        : openEndingPlaces(),
    confirmDraft: () =>
      saveEndingPlace(
        originChoices.find(place => place.id === originSelection),
        'LOCATION'
      ),
    cancel: cancelEndpointEdit,
  };
  const pickerView = {
    query: originQuery,
    choices: originChoices.map(choice => ({ ...choice, name: shownPlace(choice.name) })),
    selection: originSelection,
    loading: originLoading,
    status: originStatus,
    manualOpen: manualOrigin,
    purpose: originPurpose.current,
    pickerChoice: endpointPickerChoice.current,
    endpointDraft,
    endpointSaving,
    sameMeeting: sameMeetingPicker,
    deviceLocation: observation?.source === 'DEVICE',
    busy,
    hasTraveller: Boolean(userId),
    locating,
    hasBias: Boolean(currentSearchBias()),
    attribution,
  };
  const pickerActions = {
    changeQuery: changeOriginQuery,
    find: findOrigins,
    locate,
    openPlaces: openStartingPlaces,
    choose: chooseOriginPlace,
    toggleManual: () => setManualOrigin(!manualOrigin),
    confirmMeeting: place => saveEndingPlace(place, 'SAME_AS_MEETING_POINT'),
    searchAnother: searchAnotherMeetingMatch,
  };
  const locationPicker = <PlacePicker view={pickerView} actions={pickerActions} />;
  const meetingMatches = <PlacePicker meeting view={pickerView} actions={pickerActions} />;

  return (
    <section className="content-section explore">
      <div className="explore-intro">
        <h2>Make the most of your free time</h2>
        <p className="explore-muted">Discover worthwhile places, with or without a next commitment.</p>
      </div>
      <PreferencesPanel
        tripId={tripId}
        onSaved={() => {
          setWithoutPreferences(false);
          setPreferencesSaves(count => count + 1);
        }}
      />
      <HiddenPlacesPanel tripId={tripId} refreshKey={hiddenVersion} onRestored={unhidePlace} />
      {planAdded && (
        <p className="explore-notice" role="status">
          {planAdded}
        </p>
      )}
      <form onSubmit={explore}>
        <section className="explore-card" aria-labelledby="opportunities-title">
          <h3 id="opportunities-title">{STEP.time}. Your available time</h3>
          <label className="explore-field explore-traveler">
            Traveler
            <select
              required
              value={userId}
              onChange={event => {
                changeInput(setUserId, event.target.value);
                clearArrivalContext();
                setStartPoint({ observation: null, latitude: '', longitude: '' });
              }}
            >
              <option value="">Select a trip member</option>
              {members.map(member => (
                <option key={member.id} value={member.user.id}>
                  {member.user.name || `Member ${member.id}`}
                </option>
              ))}
            </select>
          </label>
          <AvailableWindows
            key={`${tripId}|${actorId}|${userId}`}
            openEnded={openEnded}
            userId={userId}
            ownHours={String(actorId) === userId}
            schedule={schedule}
            days={tripDays}
            selectedDay={selectedDay}
            opportunity={opportunity}
            context={context}
            contextLoading={contextLoading}
            windowPreview={windowPreview}
            endEstimates={endEstimates}
            timeZoneClarifications={timeZoneClarifications}
            selectable={selectableWindow}
            inspectable={inspectableWindow}
            load={loadOpportunities}
            onSelectWindow={selectWindow}
            onEdited={invalidateRecommendations}
            onError={setError}
            onClarifyZone={(itemId, value) => setTimeZoneClarifications(current => ({ ...current, [itemId]: value }))}
            onRememberZone={rememberItemZone}
            onSetHoursZone={() => setHoursOpen({ zone: null })}
          >
            {String(actorId) === userId && (
              <ExplorationHours
                key={`${tripId}|${actorId}|${userId}`}
                tripId={tripId}
                userId={userId}
                selectedDay={selectedDay}
                zone={openEnded ? null : selectedPlaceTimezone?.zone}
                windowZone={opportunity?.timeZone}
                savedHours={schedule?.hours}
                savedVersion={schedule?.hoursVersion}
                open={hoursOpen}
                onEdited={invalidateRecommendations}
                onSaveStart={() => setError('')}
                onSaved={hoursSaved}
                onStatus={setHoursStatus}
              />
            )}
          </AvailableWindows>
        </section>
        {!openEnded && endpointEvidence?.reservationId && (
          <PreviousActivity
            window={opportunity}
            endsAt={calendarTime(opportunity.before.end, opportunity.before.localEnd, opportunity.before.timeZone)}
            endpoint={endpointView}
            busy={busy}
            loading={originLoading}
            canConfirm={originChoices.some(place => place.id === originSelection && place.coordinates)}
            picker={
              originPurpose.current === 'ENDPOINT' && (changingOrigin || manualOrigin)
                ? sameMeetingPicker ? meetingMatches : locationPicker
                : null
            }
            actions={endpointActions}
          />
        )}
        <section className="explore-card" aria-labelledby="explore-location-title">
          <h3 id="explore-location-title">{STEP.start}. Your exploration starting point</h3>
          {!openEnded && !opportunity && (
            <p className="explore-muted">You can choose a starting place now. Select a verified window before planning routes.</p>
          )}
          <>
            <StartPoint
              startPoint={{ ...startPoint, originName: shownPlace(originName) }}
              shown={displayObservation}
              placeSelected={Boolean(selectedOriginPlaceId)}
              selected={originSelected}
              rememberedProblem={rememberedStartProblem}
              stale={Boolean(result && !result.locationFresh)}
              manualOpen={manualOrigin}
              showPicker={originPurpose.current === 'ORIGIN' && (changingOrigin || manualOrigin)}
              picker={locationPicker}
              time={time}
              onOpenPlaces={openStartingPlaces}
              onReconfirm={reconfirmStartingPoint}
              onToggleManual={searchStartByName}
            />
            {selectedPlaceTimezone &&
              (!selectedPlaceTimezone.zone ||
                (savedHoursZone && savedHoursZone !== selectedPlaceTimezone.zone) ||
                hoursStatus.failed) && (
              <p role="status">
                {selectedPlaceTimezone.zone
                  ? `Selected place timezone: ${selectedPlaceTimezone.zone}.`
                  : 'The selected place did not provide a reliable timezone. Choose the timezone in Exploration hours.'}
                {selectedPlaceTimezone.zone &&
                  savedHoursZone &&
                  savedHoursZone !== selectedPlaceTimezone.zone &&
                  ' This differs from your exploration timezone; your explicit setting has not been changed.'}
                {!openEnded && schedule?.hours && String(actorId) === userId && (
                  <button type="button" onClick={() => setHoursOpen({ zone: selectedPlaceTimezone.zone || null })}>
                    {selectedPlaceTimezone.zone ? 'Use selected place timezone…' : 'Choose exploration timezone'}
                  </button>
                )}{' '}
                Review and save exploration hours to apply a timezone. Activity timezones are unchanged.
              </p>
            )}

            {repositioningNeeded &&
              modeOverride('Travel to your starting point', repositioningMode, value => changeJourneyMode(setRepositioningMode, value))}
            {repositioningApplicable && !repositioningNeeded && (
              <p className="explore-muted">
                The starting point matches the activity ending location; no repositioning is needed. Your travel-mode preference is
                retained.
              </p>
            )}
            {repositioningNeeded && !startPlan && (
              <p className="explore-muted">Travel to your starting point needs verification · {modeLabels[repositioningMode || mode]}.</p>
            )}
            {originSelected && !openEnded && !endingNotReady && !commitmentNotReady && !startPlan && (
              <button type="button" disabled={busy || contextLoading || windowPreview?.status === 'LOADING'} onClick={checkTravelPreview}>
                {windowPreview?.status === 'LOADING' ? 'Checking travel…' : 'Check travel and start time'}
              </button>
            )}
            {startPlan?.status === 'READY' && startPlan.repositioning && (
              <div className="explore-muted" aria-label="Travel to your exploration starting point">
                <p>
                  {shownPlace(endingName || endpointEvidence?.name) || endpointEvidence?.address || 'Activity ending location'} →{' '}
                  {shownPlace(originName) || 'Your exploration starting point'}
                </p>
                {Number.isFinite(Date.parse(startPlan.repositioning.arrivalAt) - Date.parse(startPlan.repositioning.departureAt)) &&
                Date.parse(startPlan.repositioning.arrivalAt) >= Date.parse(startPlan.repositioning.departureAt) ? (
                  <p>
                    {routeMinutes(startPlan.repositioning)}
                    {' '}
                    minutes{' '}
                    {startPlan.repositioning.mode === 'WALK'
                      ? 'walking'
                      : startPlan.repositioning.mode === 'DRIVE'
                        ? 'driving'
                        : startPlan.repositioning.mode === 'TRANSIT'
                          ? 'by transit'
                          : 'travel'}{' '}
                    to your starting point. Travel from there to each recommendation is shown separately.
                  </p>
                ) : (
                  <p>Travel time to your starting point is not available.</p>
                )}
              </div>
            )}
            <details key={opportunity?.id || 'open-ended'} className="explore-details">
              <summary>Start later</summary>
              <label className="explore-field">
                Exploration start time
                <input
                  type="time"
                  step="60"
                  value={requestedStart}
                  onChange={event => {
                    invalidateRecommendations();
                    setRequestedStart(event.target.value);
                  }}
                />
              </label>
              {latestStart && (
                <small>
                  Latest estimated start: {time(latestStart, startZone)} · direct travel only; visiting time is checked when you find
                  places.
                </small>
              )}
              {requestedStartInstant &&
                localDateTime(requestedStartInstant, startZone).slice(0, 10) !==
                  localDateTime(openEnded ? new Date().toISOString() : opportunity?.earliestStart, startZone).slice(0, 10) && (
                  <small>{formatDay(requestedStartInstant, { zone: startZone })}</small>
                )}
            </details>
            {needsAdjustedStart && !startTimeSupported && (
              <p role="status">The updated backend is required to calculate travel to your starting point and delays.</p>
            )}
            {!validRequestedStart && <p role="status">{requestedStartError}</p>}
            {!endpointEvidence?.reservationId && opportunity?.before && !endingLocation && observation && (
              <p role="status">
                Confirm where {stopTitle(opportunity.before, names, PREVIOUS)} ends before choosing a different starting point.
              </p>
            )}
            {earliestStart && (
              <p className="explore-muted">
                Earliest feasible start:{' '}
                {time(earliestStart, openEnded ? tripHoursZone(schedule?.hours) || undefined : opportunity?.timeZone)}.
              </p>
            )}
          </>
        </section>
        <section className="explore-card">
          <h3>{STEP.next}. Next commitment</h3>
          {debugOn() && statusLine(contextStatus, statusSource.from) && (
            <p className="explore-muted">{statusLine(contextStatus, statusSource.from)}</p>
          )}
          {!openEnded && !opportunity && dayCommitment && (
            <div role="status">
              <p className="explore-commitment-name">Next commitment: {stopTitle(dayCommitment, names, NEXT)}</p>
              <p>Starts: {calendarTime(dayCommitment.startsAt, dayCommitment.scheduledLocalStart, dayCommitment.timeZone)}</p>
              {dayCommitment.requiredArrivalAt && <p>Required arrival: {time(dayCommitment.requiredArrivalAt, dayCommitment.timeZone)}</p>}
              <p className="explore-muted">
                This activity remains in your schedule even when no exploration window remains. Select an available window to plan around
                its own boundary.
              </p>
            </div>
          )}
          {openEnded ? null : opportunity && commitment ? (
            <>
              {windowCommitment(opportunity) &&
                modeOverride('Travel to next booking', onwardMode, value => changeJourneyMode(setOnwardMode, value))}
              <p className="explore-commitment-name">
                {opportunity ? 'Next: ' : 'Next commitment: '}
                {stopTitle(commitment, names, NEXT)}
              </p>
              {!commitment.startsAt && (
                <p className="explore-muted">
                  Scheduled local time:{' '}
                  {commitment.scheduledLocalStart
                    ? commitment.scheduledLocalStart.replace('T', ' ').replace(/\.\d+$/, '')
                    : 'Not available in this response.'}
                </p>
              )}
              <dl className="explore-timing">
                <div>
                  <dt>{commitment.arrivalPolicy === 'PLANNED_ACTIVITY_BOUNDARY_NOT_FIXED' ? 'Planned start' : 'Starts'}</dt>
                  <dd>{commitment.startsAt ? time(commitment.startsAt, commitment.timeZone) : 'Start time not yet resolved'}</dd>
                </div>
                <div>
                  <dt>
                    {commitment.arrivalPolicy === 'DOCUMENTED_REQUIRED_ARRIVAL'
                      ? 'Required arrival'
                      : commitment.arrivalPolicy === 'PLANNED_ACTIVITY_BOUNDARY_NOT_FIXED'
                        ? 'Plan resumes by'
                        : 'Arrive by'}
                  </dt>
                  <dd>
                    {commitment.requiredArrivalAt
                      ? time(commitment.requiredArrivalAt, commitment.timeZone)
                      : 'Arrival time not yet resolved'}
                  </dd>
                </div>
              </dl>
              {commitment.timeZone && <p className="explore-muted">{commitment.timeZone}</p>}
              {resolutionNeeded && (
                <div className="explore-notice" role="status">
                  <strong>
                    {contextStatus === 'NEEDS_TIMEZONE'
                      ? 'Confirm this commitment’s timezone.'
                      : contextStatus === 'NEEDS_TIMEZONE_RESOLUTION'
                        ? 'This scheduled local time needs clarification.'
                        : contextStatus === 'DESTINATION_LOOKUP_UNAVAILABLE'
                          ? 'We could not check the saved meeting point just now. Try again in a moment, or choose it below.'
                          : 'Confirm your meeting or entry point.'}
                  </strong>
                  {contextWarnings.length > 0 && (
                    <details>
                      <summary>Resolution details</summary>
                      <p>{contextWarnings[0]}</p>
                    </details>
                  )}
                  <p>
                    {contextStatus === 'NEEDS_TIMEZONE_RESOLUTION'
                      ? 'Confirm the actual scheduled local time and its timezone in your itinerary. ' +
                        'This search cannot guess which daylight-saving time was intended.'
                      : 'Choose the meeting point below, then confirm.'}
                  </p>
                </div>
              )}
              {knownMeetingPoint ? (
                commitment.meetingPlaceName ? <p className="explore-muted">Meeting point: {commitment.meetingPlaceName}</p> : null
              ) : checkingMeetingPoint ? (
                <p className="explore-muted" role="status">Checking the meeting point…</p>
              ) : (
                <>
              {meetingLookupStatus === 'CONFIRMED' && placeId && (
                <p className="explore-muted">
                  Meeting point: {destinationChoices.find(place => place.id === placeId)?.name || 'Confirmed selected place'}
                </p>
              )}
              {meetingLookupMessage && <p role={meetingLookupStatus === 'ERROR' ? 'alert' : 'status'}>{meetingLookupMessage}</p>}
              <div className="explore-place-choices">
                <label className="explore-field">
                  Meeting / entry place
                  <select
                    value={placeId}
                    onPointerDown={findMeetingPoints}
                    onFocus={findMeetingPoints}
                    onKeyDown={event => {
                      if (['ArrowDown', 'ArrowUp', 'Enter', ' '].includes(event.key)) findMeetingPoints();
                    }}
                    disabled={busy}
                    onChange={event => {
                      contextRequest.current?.abort();
                      contextRequest.current = null;
                      setContextLoading(false);
                      changeInput(setPlaceId, event.target.value);
                      setDestinationLat('');
                      setDestinationLng('');
                    }}
                  >
                    <option value="">
                      {destinationChoices.length
                        ? 'Choose the correct place'
                        : meetingLookupStatus === 'LOADING'
                          ? 'Loading meeting points…'
                          : contextLoading
                            ? 'Loading commitment…'
                            : meetingLookupStatus === 'EMPTY'
                              ? 'No verified matches — reopen to retry'
                              : meetingLookupStatus === 'ERROR'
                                ? 'Lookup failed — reopen to retry'
                                : 'Open to load meeting points'}
                    </option>
                    {destinationChoices.map(place => (
                      <option key={place.id} value={place.id}>
                        {place.name} — {place.address}
                      </option>
                    ))}
                  </select>
                </label>
                <details className="explore-details" hidden={!destinationChoices.length}>
                  <summary>Compare matching places</summary>
                  {destinationChoices.map(place => (
                    <div key={place.id}>
                      <p>
                        <strong>{place.name}</strong>
                        <br />
                        {place.address}
                        <br />
                        Timezone: {place.timeZone || 'Not available'} ·{' '}
                        {link(place.mapsUri) && (
                          <a href={link(place.mapsUri)} target="_blank" rel="noreferrer">
                            View on Google Maps ↗
                          </a>
                        )}
                      </p>
                    </div>
                  ))}
                </details>
                {destinationChoices.some(place => place.attributions?.length) && (
                  <p className="explore-attribution">{attribution(destinationChoices.flatMap(place => place.attributions || []))}</p>
                )}
                <p className="explore-google" translate="no">
                  Google Maps
                </p>
              </div>
              {!commitment.timeZone && (
                <div className="explore-notice">
                  <label className="explore-field">
                    Confirm timezone for {stopTitle(commitment, names, NEXT)}
                    <input
                      value={zone}
                      list="explore-timezones"
                      placeholder="e.g. Area/City"
                      onChange={event => clarifyTimezone(event.target.value)}
                      aria-describedby="explore-timezone-help"
                    />
                  </label>
                  <datalist id="explore-timezones">
                    {(Intl.supportedValuesOf ? Intl.supportedValuesOf('timeZone') : []).map(name => (
                      <option key={name} value={name} />
                    ))}
                  </datalist>
                  <p id="explore-timezone-help">
                    Choose the IANA timezone of this commitment's scheduled local time. It applies only to this itinerary item; verified
                    source or destination timezones take priority.
                  </p>
                  <button type="button" onClick={confirmCommitment} disabled={busy || contextLoading || !zone.trim()}>
                    Confirm timezone & retry
                  </button>
                </div>
              )}
              <button
                type="button"
                onClick={confirmCommitment}
                disabled={busy || contextLoading || (!commitment.destination && !placeId && destinationLat === '')}
              >
                Confirm meeting point
              </button>
                </>
              )}
              {resolutionNeeded && (
                <>
                </>
              )}
            </>
          ) : (
            <p className="explore-muted">
              {contextLoading
                  ? 'Loading your next commitment…'
                  : opportunity && !windowCommitment(opportunity)
                    ? 'No next commitment within this window'
                    : !opportunity && availabilityFailed
                      ? 'Availability lookup failed. Retry availability.'
                      : !opportunity && dayCommitment
                        ? 'No exploration window selected.'
                        : !opportunity && scheduleContext
                          ? 'No upcoming commitment found for this calendar day in the current schedule.'
                          : contextStatus === 'NO_FUTURE_COMMITMENT'
                            ? 'No next scheduled commitment. Choose “Explore without a time limit” to explore without a deadline.'
                            : userId
                              ? 'Select an available window to see its next commitment. ' +
                                'Activities outside your exploration hours remain in your schedule.'
                              : 'Select your traveler to load the next assigned commitment before searching.'}
            </p>
          )}
          {!openEnded && opportunity?.after && !windowCommitment(opportunity) && (
            <p className="explore-muted">
              Next scheduled activity outside this window: {stopTitle(opportunity.after, names, NEXT)} ·{' '}
              {calendarTime(opportunity.after.start, opportunity.after.localStart, opportunity.after.timeZone, {
                month: 'short',
                day: 'numeric',
                hour: 'numeric',
                minute: '2-digit',
              })}
              . It does not extend your saved exploration hours.
            </p>
          )}
          {!openEnded && userId && !contextLoading && !opportunity && (
            <button type="button" onClick={() => loadOpportunities(true, null, true)}>
              {availabilityFailed || !scheduleContext ? 'Retry availability' : 'Refresh availability'}
            </button>
          )}
          {userId && !contextLoading && context?.status === 'DESTINATION_LOOKUP_UNAVAILABLE' && windowCommitment(opportunity) && (
            <button type="button" onClick={() => loadContext(windowCommitment(opportunity).itineraryItemId)}>
              Retry commitment lookup
            </button>
          )}

          {openEnded ? (
            <>
              <p className="explore-muted">Results won't be checked against your next booking.</p>
              <p className="explore-muted">Places found this way cannot be added to your itinerary from here.</p>
              <p>
                <button type="button" className="explore-link" onClick={backToSchedule}>
                  Back to my schedule
                </button>
              </p>
            </>
          ) : (
            resolutionNeeded && (
              <>
                <button type="button" className="explore-link" onClick={exploreWithoutTimeLimit}>
                  Explore without a time limit
                </button>
                <p className="explore-muted">Results won't be checked against your next booking.</p>
              </>
            )
          )}
        </section>
        <ActivityChoice step={STEP.activity} settings={settings} openEnded={openEnded} onChange={changeSettings} />
        <section className="explore-card">
          <h3>{STEP.mode}. Travel mode</h3>
          <select
            aria-label="Travel mode"
            className="explore-field"
            value={settings.mode}
            onChange={event => changeJourneyMode(setMode, event.target.value)}
          >
            {Object.keys(MODE_LABELS).map(value => (
              <option key={value} value={value}>{modeOptionLabel(value, allowedModes)}</option>
            ))}
          </select>
          {modeRefused && <p role="alert">{modeRefused}</p>}
        </section>
        <details className="explore-card explore-details">
          <summary>{STEP.more}. More options</summary>
          {!openEnded && (
            <label className="explore-field">
              Exploration mode
              <select
                value={workflow}
                onChange={event => {
                  keepingStartingPoint(() => {
                    clearSelectedWindow();
                    setWorkflow(event.target.value);
                    setScenarioLead('');
                    loadContext();
                  });
                }}
              >
                <option value="AUTO">Automatic · plan around a commitment when available</option>
                <option value="COMMITMENT_AWARE">Fit around my next booking</option>
              </select>
            </label>
          )}
          <label className="explore-field">
            Minimum visit <span>Optional · minutes</span>
            <input
              type="number"
              min="1"
              max="1440"
              placeholder="No minimum"
              value={minimum}
              onChange={event => changeInput(setMinimum, event.target.value)}
            />
          </label>
          {!openEnded && (windowCommitment(opportunity) || opportunity?.after) && (
            <details className="explore-details">
              <summary>Additional arrival settings</summary>
              <p className="explore-muted">
                These settings apply to this search and do not edit your booking. Use a timezone only when one has not been verified.
              </p>
              <div className="explore-grid">
                <label className="explore-field">
                  Arrive early (minutes)
                  <input
                    type="number"
                    min="0"
                    max="1440"
                    placeholder="Use existing arrival policy"
                    value={lead}
                    onChange={event => changeInput(setLead, event.target.value)}
                  />
                </label>
              </div>
            </details>
          )}

          {userId && (
            <button type="button" onClick={() => loadOpportunities()}>
              Refresh schedule
            </button>
          )}
          {schedule && (
            <details>
              <summary>Schedule evidence</summary>
              <ul>
                {schedule.warnings.map((warning, index) => (
                  <li key={index}>{warning}</li>
                ))}
              </ul>
            </details>
          )}
        </details>
        {error && !showComparisonError && (
          <p className="status-message error" role="alert">
            {error}
          </p>
        )}
        <FindPlaces
          step={STEP.find}
          disabled={findDisabled}
          busy={busy}
          comparing={Boolean(comparisonRequest.current)}
          openEnded={openEnded}
          boundedWindow={Boolean(opportunity && !windowCommitment(opportunity))}
          whyDisabled={whyFindIsOff}
        />
      </form>
      <section className="explore-results" aria-labelledby="explore-results-title" aria-live="polite">
        <h2 id="explore-results-title">Recommendations</h2>
        {withoutPreferences && <p className="explore-muted">Showing places without your preferences.</p>}
        <ExploreRecommendationNotice
          notes={result?.recommendation}
          hasPlaces={!!hasRecommendations}
          searchStopped={Boolean(searchFailure) || searchStoppedByLimit(result)}
          onShowWithoutPreferences={showWithoutPreferences}
        />
        {busy && !comparisonRequest.current ? (
          <p className="status-message">Checking nearby places and travel time…</p>
        ) : !result && searchFailure ? (
          <div className="explore-card explore-empty">
            <h3>Search could not be completed</h3>
            <p>No recommendations were verified. Your inputs remain available; retry when the issue shown above is resolved.</p>
          </div>
        ) : !result ? (
          <div className="explore-card explore-empty">
            <h3>Your next free-time idea starts here</h3>
            <p>
              Choose a starting location and traveler, then search. Choose bounded schedule checks or open-ended discovery. No search has
              run yet.
            </p>
          </div>
        ) : expired && hasRecommendations ? (
          <p className="explore-notice">These recommendations have expired. Search again for current timing.</p>
        ) : resolutionNeeded || result.contextStatus === 'NO_FUTURE_COMMITMENT' || result.contextStatus === 'ARRIVAL_DEADLINE_PASSED' ? (
          <div className="explore-card explore-empty">
            <h3>
              {result.contextStatus === 'NO_FUTURE_COMMITMENT'
                ? 'No upcoming commitment to plan around'
                : result.contextStatus === 'ARRIVAL_DEADLINE_PASSED'
                  ? 'Your arrival deadline has passed'
                  : 'A few commitment details need confirming'}
            </h3>
            <p>
              {result.contextStatus === 'ARRIVAL_DEADLINE_PASSED'
                ? 'Head to your commitment rather than adding a stop.'
                : result.contextStatus === 'NO_FUTURE_COMMITMENT'
                  ? 'A next commitment is needed to calculate a bounded visiting window.'
                  : 'Use the details above to resolve your destination or timezone, then search again.'}
            </p>
          </div>
        ) : (
          <>
            {staleMessage && <p className="explore-notice" role="status">{staleMessage}</p>}
            {transitTimetablesMissing(searchInputs?.mode, [...(result.feasible || []), ...(result.conditional || []), ...(result.openEnded
              || [])])
              && <p className="explore-notice" role="status">{NO_TRANSIT_TIMETABLE}</p>}
            <SortChoice value={sortBy} onChange={chooseSort} />
            {result.contextStatus === 'OPEN_ENDED' ? (
              <>
                <p className="explore-muted">
                  Activity relevance, reputation and travel estimates help you choose; no schedule fit or visit duration is assumed.
                </p>
                <div className="explore-result-heading">
                  <h3>Worth considering · known open at arrival</h3>
                  <span>
                    {result.openEnded.filter(c => c.outbound && c.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL').length} options
                  </span>
                </div>
                <p className="explore-muted">
                  Published hours support the estimated arrival. Entry, seating and individual facilities may still need confirmation.
                </p>
                <div className="explore-result-grid">
                  {result.openEnded.some(c => c.outbound && c.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL') ? (
                    <SpreadByKind
 candidates={inChosenOrder(result.openEnded.filter(c => c.outbound && c.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL'))}
 renderCard={candidateCard} fits={result.recommendation?.placeFits} />
                  ) : (
                    <p className="explore-card explore-muted">
                      No relevant options with verified opening at your arrival were found. We won’t fill this list with unrelated
                      businesses.
                    </p>
                  )}
                </div>
                <details className="explore-details">
                  <summary>
                    Other possibilities · verify hours or travel (
                    {result.openEnded.filter(c => !c.outbound || c.openingHoursEvidence !== 'PUBLISHED_OPEN_AT_ARRIVAL').length})
                  </summary>
                  <p className="explore-muted">
                    These have relevant activity categories, but they are not verified current options. Unknown hours are especially
                    important for late-night plans.
                  </p>
                  <div className="explore-result-grid">
                    {result.openEnded.filter(c => !c.outbound || c.openingHoursEvidence !== 'PUBLISHED_OPEN_AT_ARRIVAL').map(candidateCard)}
                  </div>
                </details>
                {!result.openEnded.length && (
                  <p className="explore-card explore-muted">
                    No relevant, available places were found for these inputs. Check the evidence below or change your preference or
                    departure.
                  </p>
                )}
              </>
            ) : (
              <>
                <div className="explore-result-heading">
                  <h3>Fits your schedule</h3>
                  <span>{result.feasible.length} options</span>
                </div>
                <p className="explore-muted">Calculated to fit your window. Entry availability is not guaranteed.</p>
                <div className="explore-result-grid">
                  {result.feasible.length ? (
                    <SpreadByKind candidates={inChosenOrder(result.feasible)} renderCard={candidateCard}
 fits={result.recommendation?.placeFits} />
                  ) : (
                    <p className="explore-card explore-muted">
                      No relevant places with a verified schedule fit were found. Check the possibilities below, candidate evidence, or
                      adjust your preferences.
                    </p>
                  )}
                </div>
                <div className="explore-result-heading">
                  <h3>Worth considering — verify first</h3>
                  <span>{result.conditional.length} options</span>
                </div>
                <p className="explore-muted">These may fit, but some facts still need confirmation.</p>
                <div className="explore-result-grid">
                  {result.conditional.length ? (
                    <SpreadByKind candidates={inChosenOrder(result.conditional)}
 before={inChosenOrder(result.feasible)} renderCard={candidateCard}
                      fits={result.recommendation?.placeFits} />
                  ) : (
                    <p className="explore-card explore-muted">No additional conditional possibilities were found.</p>
                  )}
                </div>
              </>
            )}
            {result.discovery?.progressStatus === 'NO_ADDITIONAL_QUALIFYING_PLACES' && (
              <p className="explore-muted">
                No additional qualifying places were found in this coverage. Earlier assessed choices remain available; see admission
                decisions for exclusions.
              </p>
            )}
            {!openEnded && searchInputs?.opportunity && (
              <ExploreActivityPlan
                key={planPanelKey(tripId, userId, opportunity?.id)}
                tripId={tripId}
                stale={staleMessage}
                initialRows={planRows.current.key === planPanelKey(tripId, userId, opportunity?.id) ? planRows.current.rows : []}
                onRowsChange={rows => { planRows.current = { key: planPanelKey(tripId, userId, opportunity?.id), rows }; }}
                context={searchInputs}
                candidates={withoutHidden([...result.feasible, ...result.conditional], hiddenIds)}
                timeZone={opportunity?.timeZone}
                startPlace={selectedPlaceTimezone}
                suggestedStart={suggestedPlanStart(opportunity)}
                isGroup={isGroup}
                onProposed={() => {
                  setPlanAdded('Proposed to the group. Open the Group tab to see the votes.');
                  planRows.current = { key: '', rows: [] };
                  clearSelectedWindow();
                }}
                onAdded={async (data, lastEndsAt) => {
                  const day = selectedDay;
                  setPlanAdded(addedMessage(true));
                  planRows.current = { key: '', rows: [] };
                  clearSelectedWindow();
                  const fresh = await loadOpportunities(false, null, true);
                  const next = windowAfterAdd(fresh?.opportunities, lastEndsAt, day, selectableWindow, windowCalendarDate);
                  if (next) chooseOpportunity(next);
                  else setPlanAdded(addedMessage(null));
                  onItineraryChanged?.();
                }}
              />
            )}
            {(result.discovery?.remaining > 0 || result.discovery?.widerSearchAvailable) && (
              <button type="button" disabled={busy || expired || Boolean(staleMessage)} onClick={event => explore(event, true)}>
                {result.discovery.remaining > 0
                  ? `Explore more places (${result.discovery.remaining} not yet assessed)`
                  : 'Search wider area'}
              </button>
            )}
          </>
        )}
        {!busy && <NotesLeftOutLine result={result} onBringBack={bringBackFromNotes} />}
        {!busy && <AvoidedHiddenLine result={result} />}
        {!busy && <BeyondLimitLine result={result} />}
        {!busy && combineCuisineNotices(result?.recommendation?.notices).line && (
          <p className="explore-muted">{combineCuisineNotices(result.recommendation.notices).line}</p>
        )}
        <RestPlanner
          ref={restPlanner}
          key={`${tripId}|${actorId}|${userId}`}
          tripId={tripId}
          visible={
            hasRecommendations && !expired && !staleMessage && !openEnded && Boolean(windowCommitment(opportunity) || opportunity?.after)
          }
          result={result}
          opportunity={opportunity}
          searchInputs={searchInputs}
          planningContext={planningContext}
          requestVersion={requestVersion}
          onwardMode={onwardMode}
          onOnwardMode={setOnwardMode}
          busy={busy}
          search={search}
          modeOverride={modeOverride}
          attribution={attribution}
        />
        {hasRecommendations && !expired && !staleMessage && !resolutionNeeded && (
          <details className="explore-card explore-details" open={compareIds.length > 0 || Boolean(comparison) || undefined}>
            <summary>Compare destinations & what-if plans</summary>
            {error && showComparisonError && (
              <p className="status-message error" role="alert">
                {error}
              </p>
            )}
            <p className="explore-muted">
              Pick two places to see them side by side, then try 'what if' - leave later or travel another way.
            </p>
            <button type="button" onClick={() => compare(false)} disabled={busy || !compareIds.length}>
              {busy ? 'Comparing…' : 'Compare selected destinations'}
            </button>
            {comparison && (
              <ExploreComparisons
                key={comparison.assessedAt}
                response={comparison}
                selectedPlaceIds={compareIds}
                selectedPlaces={[...result.feasible, ...result.conditional, ...(result.openEnded || [])].map(candidate => candidate.place)}
                preference={searchInputs.preference || 'ANYTHING'}
                intent={searchInputs.intent}
              >
                <section className="explore-whatif-controls" aria-labelledby="explore-whatif-title">
                  <h4 id="explore-whatif-title">What if you…</h4>
                  <div className="explore-grid">
                    <label className="explore-field">
                      Travel another way
                      <select value={scenarioMode} onChange={event => changeScenario(setScenarioMode, event.target.value)}>
                        <option value="">Same as now ({modeLabels[searchInputs.mode]})</option>
                        {Object.keys(modeLabels).map(value => (
                          <option key={value} value={value}>
                            {modeOptionLabel(value, allowedModes)}
                          </option>
                        ))}
                      </select>
                    </label>
                    {scenarioNote && <p className="explore-muted" role="status">{scenarioNote}</p>}
                    <label className="explore-field">
                      Leave later by (minutes)
                      <input
                        type="number"
                        min="0"
                        max="1440"
                        disabled={Boolean(scenarioDeparture)}
                        value={delay}
                        onChange={event => changeScenario(setDelay, event.target.value)}
                      />
                    </label>
                    <details className="explore-details">
                      <summary>More options</summary>
                    <label className="explore-field">
                      Alternative minimum visit
                      <input
                        type="number"
                        min="1"
                        max="1440"
                        value={scenarioMinimum}
                        placeholder="Keep original"
                        onChange={event => changeScenario(setScenarioMinimum, event.target.value)}
                      />
                    </label>
                    {result.nextCommitment && (
                      <label className="explore-field">
                        Alternative arrival buffer
                        <input
                          type="number"
                          min="0"
                          max="1440"
                          value={scenarioLead}
                          placeholder="Keep original"
                          onChange={event => changeScenario(setScenarioLead, event.target.value)}
                        />
                      </label>
                    )}
                  <details className="explore-details">
                    <summary>Choose an exact alternative departure</summary>
                    <label className="explore-field">
                      Alternative departure · {result.nextCommitment?.timeZone || scenarioZone || departureZone || 'timezone required'}
                    </label>
                    {!result.nextCommitment?.timeZone && (
                      <label className="explore-field">
                        Alternative departure timezone
                        <input
                          value={scenarioZone}
                          placeholder="e.g. Area/City"
                          onChange={event => {
                            changeScenario(setScenarioZone, event.target.value);
                          }}
                        />
                      </label>
                    )}
                    <LocalDateTimeInput
                      label="Alternative departure"
                      value={scenarioDeparture}
                      onChange={value => changeScenario(setScenarioDeparture, value)}
                      help="Overrides the delay above. Clear to return to a relative delay."
                    />
                  </details>
                    </details>
                  </div>
                  <button type="button" onClick={() => compare(true)} disabled={busy}>
                    {busy ? 'Checking…' : 'Show what changes'}
                  </button>
                </section>
              </ExploreComparisons>
            )}
          </details>
        )}
        {result && (
          <>
            {debugOn() && <details className="explore-details">
              <summary>Search context & verification notes</summary>
              <p>
                Assessed {time(result.assessedAt)} · valid until {time(result.expiresAt)}.
              </p>
              <p>Location: {result.locationFresh ? 'fresh' : 'stale / imprecise'}.</p>
              {commitment && (
                <>
                  <p>Arrival policy: {commitment.arrivalPolicy.replaceAll('_', ' ').toLowerCase()}.</p>
                  <p>Timezone source: {commitment.timezoneSource.replaceAll('_', ' ').toLowerCase()}.</p>
                </>
              )}
              {BLOCKING_CONTEXT_STATUSES.has(result.contextStatus) && (
                <p>
                  Search is blocked for {stopTitle(commitment, names, NEXT) || 'the selected traveler'}. Resolve the issue shown in
                  the commitment section, then retry. Other search inputs and per-item timezone confirmations are retained.
                </p>
              )}
              <p>Ranking: {result.rankingStatus.replaceAll('_', ' ').toLowerCase()}.</p>
              <ul>
                {result.warnings.map((warning, index) => (
                  <li key={index}>{warning}</li>
                ))}
              </ul>
              <p>
                {result.excludedCount} {result.contextStatus === 'OPEN_ENDED' ? 'unavailable' : 'infeasible'} options excluded.
              </p>
              {result.discovery?.usage && (
                <p>
                  Google calls this request: {result.discovery.usage.requestCalls}/{result.discovery.usage.requestLimit};{' '}
                  shared hourly allowance: {result.discovery.usage.hourlyCalls}/{result.discovery.usage.hourlyLimit}, resets{' '}
                  {time(result.discovery.usage.hourlyResetsAt)}.{' '}
                  Failed attempts are conservatively accounted.
                </p>
              )}
              {result.discovery && (
                <>
                  <p>
                    Discovery radius: {result.discovery.radiusMeters} metres. Local discovery is shared across modes;{' '}
                    {result.contextStatus === 'OPEN_ENDED'
                      ? 'outbound routes and hours inform suitability.'
                      : 'routes determine feasibility.'}
                  </p>
                  <details>
                    <summary>Candidate admission decisions</summary>
                    <ul>
                      {result.discovery.decisions?.map(decision => (
                        <li key={decision.id}>
                          {decision.name}: {decision.stage.toLowerCase().replaceAll('_', ' ')} · category{' '}
                          {decision.primaryType || 'unknown'} · base score {decision.selectionScore.toFixed(2)}
                          {decision.reasons.length > 0 && ` · ${decision.reasons.join(', ')}`}
                        </li>
                      ))}
                    </ul>
                  </details>
                </>
              )}
            </details>}
            <p className="explore-google" translate="no">
              Google Maps
            </p>
          </>
        )}
      </section>
    </section>
  );
}
