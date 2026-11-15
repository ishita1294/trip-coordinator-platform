import { readUiSession, writeUiSession, uiKey, windowSelectionContext, matchesWindowSelectionContext } from '../utils/uiSession.js';
import { apiFetch } from '../api/authenticatedApi.js';
import { useEffect, useRef, useState } from 'react';
import { localInstant, localDateTime } from '../utils/exploreTime';
import { windowCalendarDate, nextCalendarCommitment, automaticTripDay } from '../utils/exploreCalendar.js';
import ExploreComparisons from './ExploreComparisons';
import ExploreRecommendationCard from './ExploreRecommendationCard';
import LocalDateTimeInput from './LocalDateTimeInput';
import ExploreActivityPlan from './ExploreActivityPlan';
import { formatDay, formatDayTime, formatTime } from '../utils/dateFormat.js';

/**
 * Shows a recorded boundary (an exact moment, or a local clock value when only that is known) in the shared
 * format. Passing `options.hour` without a month/day asks for the clock time alone, as the window list does.
 */
const calendarTime = (instant, local, zone, options = {}) =>
  instant ? time(instant, zone, options) : local ? time(local, null, options) : 'Unknown';

/** Formats an instant for display in the given time zone ("Thu 12 Nov, 9:00 AM"), or 'Unknown' when there is none. */
const time = (value, zone, options = {}) =>
  options.hour && !options.month && !options.day ? formatTime(value, { zone }) : formatDayTime(value, { zone });

/** Builds the message for a failed request, adding the next time the request may be tried when the server gives one. */
const problemMessage = (data, fallback) => {
  const message = data.detail || data.message || fallback;
  const retry = data.retryAt && new Date(data.retryAt);
  return retry && !Number.isNaN(retry.getTime()) ? `${message} Next eligible time: ${formatDayTime(retry.toISOString())}.` : message;
};

// Mirror interval validation for actionable feedback; the server remains authoritative.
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
        return `${label}: enter a valid IANA timezone, such as Asia/Kolkata.`;
      }
    }
  }
  if (!Number.isInteger(hours.minimumRestMinutes) || hours.minimumRestMinutes < 0 || hours.minimumRestMinutes > 1440)
    return 'Rest / preparation warning must be between 0 and 24 hours in whole minutes.';
  return '';
}

const validPlaceId = id => typeof id === 'string' && /^[A-Za-z0-9_-]{1,255}$/.test(id);
const freshObservation = location =>
  Boolean(
    location?.coordinates &&
      Number.isFinite(location.coordinates.latitude) &&
      Number.isFinite(location.coordinates.longitude) &&
      Number.isFinite(Date.parse(location.observedAt)) &&
      Date.parse(location.observedAt) >= Date.now() - 300000 &&
      Date.parse(location.observedAt) <= Date.now() + 60000 &&
      (location.accuracyMeters == null || location.accuracyMeters <= 500) &&
      (location.source === 'SELECTED' || (location.source === 'DEVICE' && location.accuracyMeters != null))
  );

const bookingEndpointChoice = booking =>
  ({
    USER_CONFIRMED_SAME_AS_MEETING: 'SAME_AS_MEETING_POINT',
    UNKNOWN: 'UNKNOWN',
    USER_CONFIRMED: 'LOCATION',
    USER_CONFIRMED_PLACE_ID: 'LOCATION',
  })[booking?.endingLocationSource] || null;

const shortActivity = name => (name?.length > 28 ? `${name.slice(0, 27).trimEnd()}…` : name);

const link = uri => (/^https?:\/\//i.test(uri || '') ? uri : undefined);

/** The commitment that bounds a free-time window: its own constraining commitment when set, otherwise the booking after it. */
function windowCommitment(window) {
  return window && Object.prototype.hasOwnProperty.call(window, 'constrainingCommitment') ? window.constrainingCommitment : window?.after;
}

/** The three travel modes of a journey (getting to the start, exploring, onward), each defaulting to the main mode. */
const effectiveModes = input => ({
  repositioning: input.repositioningMode || input.mode,
  exploration: input.mode,
  onward: input.onwardMode || input.mode,
});
/** True when two sets of journey modes are equal. */
const sameModes = (first, second) => first && second && ['repositioning', 'exploration', 'onward'].every(leg => first[leg] === second[leg]);
/** Throws unless the server confirmed the journey modes that were asked for. */
function verifyModes(actual, input) {
  if (actual ? !sameModes(actual, effectiveModes(input)) : input.repositioningMode || input.onwardMode)
    throw new Error('Journey modes were not verified by the backend. Refresh using a compatible backend before relying on this plan.');
}

// Labels describe IANA regions, not fixed offsets (which change with the date).
const explorationTimezones = [...new Set(['UTC', ...(Intl.supportedValuesOf?.('timeZone') || [])])];
/** A readable label for a time zone name. */
const timezoneLabel = zone => zone.replaceAll('_', ' ').replaceAll('/', ' / ');
/** Returns the time zone name if it is a valid zone, otherwise null. */
const placeTimezone = value => {
  if (typeof value !== 'string' || !(value === 'UTC' || value.includes('/'))) return null;
  try {
    new Intl.DateTimeFormat('en', { timeZone: value }).format();
    return value;
  } catch {
    return null;
  }
};

/**
 * The Explore tab of a trip: the traveler picks a free-time window, sees the commitment that follows it, looks up starting and ending
 * places, searches for places that fit, compares visits and adds chosen activities to the itinerary.
 */
export default function ExploreTab({ tripId, initialMembers, membersObservedAt, actorId, onItineraryChanged }) {
  const [completedAt, setCompletedAt] = useState({});
  const [expectedEndInputs, setExpectedEndInputs] = useState({});
  const [endEstimates, setEndEstimates] = useState({});
  const [startTimeSupported, setStartTimeSupported] = useState(false);
  const [endingLocation, setEndingLocation] = useState(null);
  const [endingName, setEndingName] = useState('');
  const [endpointResolution, setEndpointResolution] = useState('IDLE');
  const [endpointChoice, setEndpointChoice] = useState(null);
  const [endpointDraft, setEndpointDraft] = useState(null);
  const [endpointSaving, setEndpointSaving] = useState(false);
  const [endpointFeedback, setEndpointFeedback] = useState(null);
  const [endpointChoiceStatus, setEndpointChoiceStatus] = useState('IDLE');
  // Set after a reload when the booking already holds the answer "I do not know yet" (see rememberSavedUnknownAnswer).
  const [savedUnknownAnswer, setSavedUnknownAnswer] = useState(null);
  const endpointPickerChoice = useRef(null);
  const endpointChoiceRequest = useRef(null);
  const savedEndpointChoice = useRef(null);
  const [requestedStart, setRequestedStart] = useState('');
  const [windowPreview, setWindowPreview] = useState(null);
  const previewRequest = useRef(null);
  const previewAllowed = useRef(false);
  const [schedule, setSchedule] = useState(null);
  // DB-only bootstrap metadata is independent of a selected window's routing context.
  const [scheduleContext, setScheduleContext] = useState(null);
  const [availabilityFailed, setAvailabilityFailed] = useState(false);
  const [opportunity, setOpportunity] = useState(null);
  const selectedWindow = useRef(null);
  const [selectedDay, setSelectedDay] = useState('');
  const dayExplicit = useRef(false),
    calendarSelection = useRef(null);
  const [hoursDraft, setHoursDraft] = useState(null);
  const [hoursSaving, setHoursSaving] = useState(false);
  const [hoursFeedback, setHoursFeedback] = useState(null);
  const hoursDirty = useRef(false),
    hoursDraftVersion = useRef(0),
    hoursRequest = useRef(null),
    hoursPanel = useRef(null);
  const [restCandidate, setRestCandidate] = useState('');
  const [restLocation, setRestLocation] = useState(null);
  const [choosingRest, setChoosingRest] = useState(false);
  const [restResult, setRestResult] = useState(null);
  const [restBusy, setRestBusy] = useState(false);
  const [restError, setRestError] = useState('');
  const restRequest = useRef(null);
  const autoSelected = useRef(false);
  const travelerRef = useRef(null);
  const [changingOrigin, setChangingOrigin] = useState(false);
  const [originName, setOriginName] = useState('');
  const [explicitOrigin, setExplicitOrigin] = useState(null);
  const uiSessionKey = uiKey(actorId, 'explore', tripId);
  const restoration = useRef(null);
  const [workflow, setWorkflow] = useState('AUTO');
  calendarSelection.current = { day: selectedDay, openEnded: workflow === 'OPEN_ENDED' };
  const [departureZone, setDepartureZone] = useState('');
  const [, setDeparture] = useState('');
  const [searchInputs, setSearchInputs] = useState(null);
  const [planAdded, setPlanAdded] = useState('');
  const [compareIds, setCompareIds] = useState([]);
  const [comparison, setComparison] = useState(null);
  const [scenarioMode, setScenarioMode] = useState('DRIVE');
  const [delay, setDelay] = useState('30');
  const [scenarioZone, setScenarioZone] = useState('');
  const [scenarioDeparture, setScenarioDeparture] = useState('');
  const [scenarioMinimum, setScenarioMinimum] = useState('');
  const [scenarioLead, setScenarioLead] = useState('');
  const scheduleRequest = useRef(null);
  const scheduleInputs = useRef(null);
  const scheduleRevision = useRef(null);
  const comparisonRequest = useRef(null);
  const [members, setMembers] = useState([]);
  const [userId, setUserId] = useState('');
  useEffect(() => setPlanAdded(''), [tripId, userId]);
  const [latitude, setLatitude] = useState('');
  const [longitude, setLongitude] = useState('');
  const [observation, setObservation] = useState(null);
  const [originSelection, setOriginSelection] = useState('');
  const [selectedPlaceTimezone, setSelectedPlaceTimezone] = useState(null);
  const [manualOrigin, setManualOrigin] = useState(false);
  const [originQuery, setOriginQuery] = useState('');
  const [originChoices, setOriginChoices] = useState([]);
  const [originStatus, setOriginStatus] = useState('');
  const [originLoading, setOriginLoading] = useState(false);
  const originRequest = useRef(null);
  const originLookupKind = useRef(null);
  const originPurpose = useRef('ORIGIN');
  const [zone, setZone] = useState('');
  const [timeZoneClarifications, setTimeZoneClarifications] = useState({});
  const [mode, setMode] = useState('WALK');
  const [repositioningMode, setRepositioningMode] = useState('');
  const [onwardMode, setOnwardMode] = useState('');
  const [travelToRestMode, setTravelToRestMode] = useState('');
  const [preference, setPreference] = useState('ANYTHING');
  const [intent, setIntent] = useState('');
  const [context, setContext] = useState(null);
  const [contextLoading, setContextLoading] = useState(false);
  const [minimum, setMinimum] = useState('');
  const [destinationLat, setDestinationLat] = useState('');
  const [destinationLng, setDestinationLng] = useState('');
  const [lead, setLead] = useState('');
  const [placeId, setPlaceId] = useState('');
  const [destinationChoices, setDestinationChoices] = useState([]);
  const [meetingPointQuery, setMeetingPointQuery] = useState('');
  const [meetingLookupStatus, setMeetingLookupStatus] = useState('IDLE');
  const [meetingLookupMessage, setMeetingLookupMessage] = useState('');
  const meetingLookupInFlight = useRef(false);
  const [commitment, setCommitment] = useState(null);
  const [result, setResult] = useState(null);
  const [searchFailure, setSearchFailure] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [locating, setLocating] = useState(false);
  const [expired, setExpired] = useState(false);
  const request = useRef(null);
  const contextRequest = useRef(null);
  const membersTrip = useRef(null);
  const requestVersion = useRef(0);

  useEffect(() => {
    const newContext = restoration.current?.key !== uiSessionKey || restoration.current?.tripId !== tripId;
    if (newContext) {
      restoration.current = { key: uiSessionKey, tripId, saved: readUiSession(uiSessionKey), ready: false };
      membersTrip.current = null;
      invalidateRecommendations();
      clearArrivalContext();
      setUserId('');
      setMembers([]);
      setWorkflow('AUTO');
      setMode('WALK');
      setRepositioningMode('');
      setOnwardMode('');
      setPreference('ANYTHING');
      setIntent('');
    }
    const controller = new AbortController();
    function acceptMembers(data) {
      if (controller.signal.aborted) return;
      membersTrip.current = tripId;
      setMembers(data);
      const saved = restoration.current.saved;
      const valid = id => data.some(member => String(member.user.id) === String(id));
      const previous = travelerRef.current;
      const selected =
        !newContext && valid(previous)
          ? previous
          : saved?.version === 1 && valid(saved.userId)
            ? String(saved.userId)
            : data.length === 1
              ? String(data[0].user.id)
              : '';
      if (!newContext && previous !== selected) {
        invalidateRecommendations();
        clearArrivalContext();
      }
      setUserId(selected);
      if (!selected) restoration.current.ready = true;
    }
    if (Array.isArray(initialMembers) && Date.now() - membersObservedAt < 60000) acceptMembers(initialMembers);
    else
      apiFetch(`/api/trips/${tripId}/members`, { signal: controller.signal })
        .then(async response => {
          if (!response.ok) throw new Error('Unable to load trip members.');
          return response.json();
        })
        .then(acceptMembers)
        .catch(failure => {
          if (!controller.signal.aborted) setError(failure.message);
        });
    return () => controller.abort();
  }, [tripId, actorId, initialMembers, membersObservedAt]);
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
        // Search the venue, not the booking's entrance instructions or full postal address.
        const venue = location?.name?.replace(/\s*(?:[-–—,]\s*)?(?:main\s+)?(?:entrance|entry|meeting)\b.*$/i, '').trim();
        const city = location?.address
          ?.split(',')
          .map(part => part.trim())
          .filter(Boolean)[1];
        const query = [venue, city].filter(Boolean).join(', ').slice(0, 160);
        if (query) setMeetingPointQuery(current => current || query);
      })
      .catch(() => {});
    return () => controller.abort();
  }, [tripId, commitment?.itineraryItemId]);
  async function findOrigins() {
    originRequest.current?.abort();
    originRequest.current = null;
    originLookupKind.current = 'MANUAL';
    if (!userId || membersTrip.current !== tripId) {
      setOriginStatus('Select a traveler from this trip before searching for a starting place.');
      setOriginLoading(false);
      return;
    }
    const query = originQuery.trim();
    if (query.length < 2) {
      setOriginStatus('Enter at least two characters of a place name or address.');
      return;
    }
    const controller = new AbortController();
    originRequest.current = controller;
    // Search bias is geographic context, not proof of the departure position or a restriction.
    const contextualDestination =
      !opportunity || context?.next?.itineraryItemId === windowCommitment(opportunity)?.itineraryItemId ? context?.next?.destination : null;
    const observedPoint =
      observation &&
      Date.now() - new Date(observation.observedAt).getTime() <= 300000 &&
      (observation.accuracyMeters == null || observation.accuracyMeters <= 500)
        ? { latitude: Number(latitude), longitude: Number(longitude) }
        : null;
    const bias =
      (!opportunity?.before?.flight && opportunity?.before?.coordinates) ||
      opportunity?.suggestedOrigin ||
      opportunity?.after?.coordinates ||
      contextualDestination ||
      observedPoint;
    const biasQuery = bias ? `&biasLatitude=${encodeURIComponent(bias.latitude)}&biasLongitude=${encodeURIComponent(bias.longitude)}` : '';
    const originItemId = opportunity?.before?.itineraryItemId;
    const nextItemId = opportunity?.after?.itineraryItemId || (!opportunity ? context?.next?.itineraryItemId : null);
    const areaQuery = `${originItemId ? `&originItemId=${originItemId}` : ''}${nextItemId ? `&nextItemId=${nextItemId}` : ''}`;
    const windowId = selectedWindow.current,
      lookupPurpose = originPurpose.current;
    const current = () =>
      !controller.signal.aborted &&
      originRequest.current === controller &&
      selectedWindow.current === windowId &&
      originPurpose.current === lookupPurpose;
    if (lookupPurpose === 'ENDPOINT') setEndpointResolution('RESOLVING');
    setChangingOrigin(true);
    setOriginLoading(true);
    setOriginStatus(
      endpointDraft
        ? 'Finding locations…'
        : lookupPurpose === 'ENDPOINT'
          ? 'Finding matching activity ending places…'
          : 'Finding starting places…'
    );
    setOriginChoices([]);
    setOriginSelection('');
    try {
      const response = await apiFetch(
        `/api/trips/${tripId}/explore/origins?userId=${encodeURIComponent(userId)}&query=${encodeURIComponent(
          query
        )}${biasQuery}${areaQuery}`,
        { signal: controller.signal }
      );
      let data;
      try {
        data = await response.json();
      } catch {
        throw new Error(
          `${
            lookupPurpose === 'ENDPOINT' ? 'Activity ending-place' : 'Starting-place'
          } lookup returned an unreadable response (HTTP ${response.status || 'unknown'}).`
        );
      }
      if (!response.ok)
        throw new Error(
          problemMessage(data, lookupPurpose === 'ENDPOINT' ? 'Unable to find activity ending places.' : 'Unable to find starting places.')
        );
      if (!Array.isArray(data))
        throw new Error(
          `${
            lookupPurpose === 'ENDPOINT' ? 'Activity ending-place' : 'Starting-place'
          } lookup returned an invalid response; no places were selected.`
        );
      const choices = data
        .filter(
          place =>
            place?.id &&
            place.name &&
            Number.isFinite(place.coordinates?.latitude) &&
            Number.isFinite(place.coordinates?.longitude) &&
            Math.abs(place.coordinates.latitude) <= 90 &&
            Math.abs(place.coordinates.longitude) <= 180
        )
        .map(place => ({ ...place, observedAt: new Date().toISOString() }));
      if (current()) {
        if (lookupPurpose === 'ENDPOINT') setEndpointResolution(choices.length ? 'IDLE' : 'FAILED');
        setOriginChoices(choices);
        setOriginStatus(
          choices.length
            ? lookupPurpose === 'ENDPOINT'
              ? endpointPickerChoice.current === 'SAME_AS_MEETING_POINT'
                ? 'Select the matching meeting location.'
                : 'Select the activity ending place.'
              : choices.length > 1
                ? 'Several places match. Check the addresses and select your starting place.'
                : 'Select your starting place.'
            : data.length
              ? 'Matches were returned without usable location evidence. Try a more specific name or address.'
              : lookupPurpose === 'ENDPOINT'
                ? 'No matching activity ending places found. Try a more specific name or address.'
                : 'No matching starting places found. Try a more specific name or address.'
        );
      }
    } catch (failure) {
      if (current()) {
        if (lookupPurpose === 'ENDPOINT') setEndpointResolution('FAILED');
        setOriginStatus(
          `${lookupPurpose === 'ENDPOINT' ? 'Activity ending-place search failed' : 'Starting-place search failed'}: ${failure.message}`
        );
      }
    } finally {
      if (originRequest.current === controller) {
        originRequest.current = null;
        setOriginLoading(false);
      }
    }
  }
  function loadContext(itemId = null, nameQuery = null) {
    contextRequest.current?.abort();
    setError('');
    if (nameQuery !== null) {
      setMeetingLookupStatus('LOADING');
      setMeetingLookupMessage('Finding matching meeting points…');
      setDestinationChoices([]);
      setPlaceId('');
      setDestinationLat('');
      setDestinationLng('');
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
        if (!controller.signal.aborted) {
          if (nameQuery !== null) {
            setMeetingLookupStatus('ERROR');
            setMeetingLookupMessage(`Meeting-point lookup failed: ${failure.message}`);
          } else setError(failure.message);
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
  scheduleInputs.current = { timeZoneClarifications, completedAt, endEstimates };
  async function loadOpportunities(includeContext = false, suppliedEstimates = null, passiveSelection = false) {
    const { timeZoneClarifications, completedAt, endEstimates } = scheduleInputs.current;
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
          completedAt: Object.fromEntries(
            Object.entries(completedAt)
              .filter(([, value]) => value)
              .map(([id, value]) => [
                id,
                localInstant(
                  value,
                  schedule?.opportunities.find(item => String(item.before?.itineraryItemId) === id)?.before?.timeZone ||
                    timeZoneClarifications[id]
                ),
              ])
          ),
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
      if (data.hours && !hoursDirty.current) {
        setHoursDraft(data.hours);
        hoursDraftVersion.current = data.hoursVersion;
      }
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
  function editHours(key, value) {
    invalidateRecommendations();
    hoursDirty.current = true;
    setHoursFeedback(null);
    setHoursDraft(current => ({ ...current, [key]: value }));
  }
  function editDayHours(key, value) {
    editHours('overrides', { ...hoursDraft.overrides, [selectedDay]: { ...hoursDraft.overrides[selectedDay], [key]: value } });
  }
  async function saveHours() {
    if (hoursSaving) return;
    const invalid = hoursValidation(hoursDraft);
    if (invalid) {
      setHoursFeedback({ error: true, message: invalid });
      return;
    }
    const controller = new AbortController();
    hoursRequest.current = controller;
    setHoursSaving(true);
    setHoursFeedback(null);
    setError('');
    const savingTrip = tripId,
      savingTraveler = userId,
      savingDay = selectedDay;
    const savedWindow = selectedWindow.current,
      chosenOrigin = explicitOrigin && observation ? { place: explicitOrigin, observation, zone: selectedPlaceTimezone } : null;
    const current = () =>
      !controller.signal.aborted &&
      hoursRequest.current === controller &&
      membersTrip.current === savingTrip &&
      travelerRef.current === savingTraveler &&
      calendarSelection.current.day === savingDay;
    try {
      const response = await apiFetch(`/api/trips/${tripId}/explore/hours`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({ hours: hoursDraft, version: hoursDraftVersion.current }),
      });
      const data = await response.json();
      if (!current()) return;
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to save exploration hours. Your changes have not been saved.'));
      hoursDirty.current = false;
      hoursDraftVersion.current = data.version;
      setHoursDraft(data.hours);
      setSchedule(previous => (previous ? { ...previous, hours: data.hours, hoursVersion: data.version } : previous));
      setHoursFeedback({ error: false, message: 'Exploration hours saved. Refreshing available windows…' });
      // Keep the chosen calendar day, but discard all old route and plan evidence.
      if (selectedDay) dayExplicit.current = true;
      clearSelectedWindow();
      autoSelected.current = true;
      const refreshed = await loadOpportunities(false, null, true);
      if (current()) {
        if (refreshed) {
          setError('');
          const sameWindow = refreshed.opportunities.find(item => item.id === savedWindow && windowCalendarDate(item) === selectedDay);
          if (sameWindow && chosenOrigin) {
            // Keep the selected map identity, but discard all old route and plan evidence.
            chooseOpportunity(sameWindow, false, false, null, true);
            previewAllowed.current = false;
            setExplicitOrigin(chosenOrigin.place);
            setLatitude(String(chosenOrigin.place.coordinates.latitude));
            setLongitude(String(chosenOrigin.place.coordinates.longitude));
            setObservation(chosenOrigin.observation);
            setOriginName(chosenOrigin.place.name);
            setSelectedPlaceTimezone(chosenOrigin.zone);
          }
        }
        setHoursFeedback({
          error: !refreshed,
          message: refreshed
            ? 'Exploration hours saved. Available windows refreshed.'
            : 'Exploration hours saved, but available windows could not be refreshed. Retry availability before planning.',
        });
      }
    } catch (failure) {
      if (current()) setHoursFeedback({ error: true, message: failure.message });
    } finally {
      if (hoursRequest.current === controller) {
        hoursRequest.current = null;
        setHoursSaving(false);
      }
    }
  }
  function clearRestAssessment() {
    restRequest.current?.abort();
    restRequest.current = null;
    setRestResult(null);
    setRestError('');
    setRestBusy(false);
  }
  async function assessRest() {
    const candidate = [...(result?.feasible || []), ...(result?.conditional || [])].find(item => item.place.id === restCandidate);
    if (!candidate || !searchInputs || restBusy) return;
    clearRestAssessment();
    setRestBusy(true);
    const controller = new AbortController();
    restRequest.current = controller;
    const version = requestVersion.current;
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
      const restContext = { ...planningContext(searchInputs), ...(onwardMode ? { onwardMode } : {}) };
      if (!sameModes(effectiveModes(restContext), effectiveModes(searchInputs))) restContext.continuation = null;
      const response = await apiFetch(`/api/trips/${tripId}/explore/rest-plan`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({
          context: restContext,
          placeId: candidate.place.id,
          leaveAt: candidate.visitEndsAt,
          restingPlaceId: restLocation?.id || null,
          ...(restLocation && travelToRestMode ? { travelToRestMode } : {}),
        }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to assess this rest plan.'));
      const expectedRestMode = restLocation ? travelToRestMode || restContext.mode : null;
      if (
        (data.travelToRestMode !== undefined ||
          data.onwardMode !== undefined ||
          (travelToRestMode && restLocation) ||
          restContext.onwardMode) &&
        (data.travelToRestMode !== expectedRestMode || data.onwardMode !== (restContext.onwardMode || restContext.mode))
      )
        throw new Error('Rest journey modes were not verified by the backend. Reassess using a compatible backend.');
      if (!controller.signal.aborted && restRequest.current === controller && version === requestVersion.current) setRestResult(data);
    } catch (failure) {
      if (!controller.signal.aborted && version === requestVersion.current) setRestError(failure.message);
    } finally {
      clearTimeout(timer);
      if (restRequest.current === controller) {
        restRequest.current = null;
        setRestBusy(false);
      }
    }
  }
  function displayWindowEnd(item) {
    const arrival =
      item.id === opportunity?.id && context?.next?.itineraryItemId === windowCommitment(item)?.itineraryItemId
        ? context?.next?.requiredArrivalAt
        : null;
    return arrival && item.latestEnd && Date.parse(arrival) < Date.parse(item.latestEnd) ? arrival : item.latestEnd;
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
  function expectedEndsToApply() {
    const result = { ...endEstimates };
    for (const [id, value] of Object.entries(expectedEndInputs)) {
      const boundary = schedule?.opportunities.find(item => String(item.before?.itineraryItemId) === id)?.before;
      if (value) result[id] = localInstant(value, boundary?.timeZone || timeZoneClarifications[id]);
      else delete result[id];
    }
    return result;
  }
  async function applyExpectedEnds() {
    invalidateRecommendations();
    try {
      await loadOpportunities(false, expectedEndsToApply());
    } catch (failure) {
      setError(failure.message);
    }
  }
  const openEnded = workflow === 'OPEN_ENDED';
  const endpointEvidence = opportunity?.before?.endingEvidence;
  // Match ExplorationStartPlanner's trusted underway exception, including freshness and accuracy.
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
  function originForPlanning(input = null) {
    const location = input ? input.location : displayObservation;
    if (freshObservation(location)) return { location };
    const id = input?.originPlaceId || selectedOriginPlaceId;
    if (validPlaceId(id)) return { originPlaceId: id };
    throw new Error('Select a starting place or refresh your current location before planning.');
  }
  function planningContext(input) {
    const { location, originPlaceId, ...context } = input;
    return { ...context, ...originForPlanning(input) };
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
  // The option that names the real meeting place, e.g. "Same as Hotel lobby", so nobody has to guess what it refers to.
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
  /**
   * After a page reload, finds out whether the traveller already answered "I do not know yet" for this booking.
   * The booking keeps that answer as the word UNKNOWN (a booking never asked about has nothing saved), so a quick
   * look at the booking is enough. A failed look is ignored: Find simply stays as it was.
   */
  function rememberSavedUnknownAnswer() {
    const controller = new AbortController();
    endpointChoiceRequest.current = controller;
    const { reservationId, version } = endpointEvidence;
    apiFetch(`/api/trips/${tripId}/itinerary/items`, { signal: controller.signal })
      .then(response => (response.ok ? response.json() : []))
      .then(items => {
        const booking = items.find(item => item.id === opportunity.before.itineraryItemId)?.reservation;
        const sameVersion = booking?.id === reservationId && booking.endingLocationVersion === version;
        if (!controller.signal.aborted && sameVersion && booking.endingLocationSource === 'UNKNOWN') {
          setSavedUnknownAnswer({ reservationId, version });
        }
      })
      .catch(() => {});
  }
  useEffect(() => {
    endpointChoiceRequest.current?.abort();
    const savedChoice = savedEndpointChoice.current;
    setEndpointChoice(
      savedChoice && savedChoice.reservationId === endpointEvidence?.reservationId && savedChoice?.version === endpointEvidence?.version
        ? savedChoice.choice
        : endpointEvidence?.confirmed
          ? null
          : 'UNKNOWN'
    );
    setSavedUnknownAnswer(null);
    if (openEnded || !endpointEvidence?.reservationId || !endpointEvidence.confirmed) {
      setEndpointChoiceStatus('IDLE');
      if (!openEnded && endpointEvidence?.reservationId) rememberSavedUnknownAnswer();
      return;
    }
    setEndpointChoiceStatus('LOADING');
    const controller = new AbortController();
    endpointChoiceRequest.current = controller;
    // Read provenance from the existing authoritative booking API; coordinates alone cannot identify Same vs Different.
    apiFetch(`/api/trips/${tripId}/itinerary/items`, { signal: controller.signal })
      .then(async response => {
        if (!response.ok) throw new Error('Unable to load the saved ending-location choice. Refresh the available windows.');
        const items = await response.json();
        const booking = items.find(item => item.id === opportunity.before.itineraryItemId)?.reservation;
        if (controller.signal.aborted) return;
        const choice = bookingEndpointChoice(booking);
        if (!choice || booking.id !== endpointEvidence.reservationId || booking.endingLocationVersion !== endpointEvidence.version)
          throw new Error('The saved ending-location choice is unavailable or changed. Refresh the available windows.');
        savedEndpointChoice.current = {
          reservationId: booking.id,
          version: booking.endingLocationVersion,
          choice,
          meeting: booking.structuredLocation,
        };
        setEndpointChoice(choice);
        setEndpointChoiceStatus('READY');
      })
      .catch(failure => {
        if (!controller.signal.aborted) {
          setEndpointChoiceStatus('ERROR');
          setError(failure.message);
        }
      }); // Existing endpoint/readiness evidence remains authoritative if provenance cannot be loaded.
    return () => controller.abort();
  }, [tripId, opportunity?.id, endpointEvidence?.reservationId, endpointEvidence?.version, openEnded]);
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
  useEffect(() => {
    if (!windowPreview?.expiresAt) return;
    const timer = setTimeout(
      () =>
        setWindowPreview({
          status: 'PROVISIONAL',
          expired: true,
          warnings: ['The travel preview expired; recommendations will check fresh routes.'],
        }),
      Math.max(0, new Date(windowPreview.expiresAt).getTime() - Date.now())
    );
    return () => clearTimeout(timer);
  }, [windowPreview?.expiresAt]);
  function inspectableWindow(item) {
    return (
      selectableWindow(item) ||
      Boolean(item.localLatestEnd && (item.localEarliestStart || item.before?.localStart)) ||
      Boolean(item.before && !item.before.localEnd && item.latestEnd)
    );
  }
  function selectableWindow(item) {
    return (
      ['NEEDS_ROUTE_EVALUATION', 'ESTIMATED_AVAILABILITY', 'READY'].includes(item.status) &&
      item.earliestStart &&
      item.latestEnd &&
      new Date(item.latestEnd).getTime() > new Date(item.earliestStart).getTime()
    );
  }
  async function findMeetingPoints() {
    if (!commitment || busy || contextLoading || meetingLookupInFlight.current || destinationChoices.length) return;
    meetingLookupInFlight.current = true;
    const itemId = commitment.itineraryItemId;
    const version = requestVersion.current;
    setMeetingLookupStatus('LOADING');
    setMeetingLookupMessage('Finding matching meeting points…');
    try {
      let query = meetingPointQuery.trim();
      if (!query) {
        const response = await apiFetch(`/api/trips/${tripId}/itinerary/items`);
        if (!response.ok) throw new Error('Unable to read the booking’s meeting-point information.');
        const items = await response.json();
        const location = items.find(item => item.id === itemId)?.reservation?.structuredLocation;
        const venue = location?.name?.replace(/\s*(?:[-–—,]\s*)?(?:main\s+)?(?:entrance|entry|meeting)\b.*$/i, '').trim();
        const city = location?.address
          ?.split(',')
          .map(part => part.trim())
          .filter(Boolean)[1];
        query = [venue, city].filter(Boolean).join(', ').slice(0, 160);
      }
      if (version !== requestVersion.current) {
        meetingLookupInFlight.current = false;
        return;
      }
      if (query.length < 2) throw new Error('The booking has no usable venue name. Its meeting point cannot be looked up by name.');
      invalidateRecommendations();
      loadContext(itemId, query);
    } catch (failure) {
      meetingLookupInFlight.current = false;
      if (version === requestVersion.current) {
        setMeetingLookupStatus('ERROR');
        setMeetingLookupMessage(`Meeting-point lookup failed: ${failure.message}`);
      }
    }
  }
  async function resolveStartingVenue(item) {
    originRequest.current?.abort();
    originLookupKind.current = 'VENUE';
    const controller = new AbortController();
    originRequest.current = controller;
    setOriginChoices([]);
    setOriginSelection('');
    const lookupPurpose = originPurpose.current;
    const resolvingEndpoint = lookupPurpose === 'ENDPOINT';
    if (resolvingEndpoint) setEndpointResolution('RESOLVING');
    setOriginLoading(true);
    setOriginStatus(`Finding the venue of ${item.before.title}…`);
    try {
      const sameMeeting = resolvingEndpoint && endpointPickerChoice.current === 'SAME_AS_MEETING_POINT';
      const saved = savedEndpointChoice.current;
      const cachedMeeting =
        sameMeeting &&
        saved?.reservationId === item.before.endingEvidence?.reservationId &&
        saved.version === item.before.endingEvidence?.version
          ? saved.meeting
          : null;
      let reservation;
      if (!cachedMeeting) {
        const response = await apiFetch(`/api/trips/${tripId}/itinerary/items`, { signal: controller.signal });
        if (!response.ok) throw new Error('Unable to read the preceding activity’s venue.');
        const items = await response.json();
        reservation = items.find(activity => activity.id === item.before.itineraryItemId)?.reservation;
      }
      const location = sameMeeting
        ? cachedMeeting || reservation?.structuredLocation
        : reservation?.endingLocation || reservation?.structuredLocation;
      // Keep an explicitly named entrance in the query; a venue listing alone does not verify it.
      const venue =
        (sameMeeting
          ? location?.name
          : location?.name?.replace(/\s*(?:[-–—,]\s*)?(?:main\s+)?(?:entrance|entry|meeting)\b.*$/i, '').trim()) || item.before.title;
      const query = [venue, location?.address].filter(Boolean).join(', ').slice(0, 160);
      if (
        controller.signal.aborted ||
        originRequest.current !== controller ||
        selectedWindow.current !== item.id ||
        originPurpose.current !== lookupPurpose
      )
        return;
      const lookup = await apiFetch(
        `/api/trips/${tripId}/explore/origins?userId=${encodeURIComponent(
          userId
        )}&originItemId=${item.before.itineraryItemId}&query=${encodeURIComponent(
          query
        )}`,
        { signal: controller.signal }
      );
      const data = await lookup.json();
      if (!lookup.ok) throw new Error(problemMessage(data, 'Unable to resolve the preceding venue.'));
      if (
        controller.signal.aborted ||
        originRequest.current !== controller ||
        selectedWindow.current !== item.id ||
        originPurpose.current !== lookupPurpose
      )
        return;
      const choices = (Array.isArray(data) ? data : data.destinationChoices || [])
        .filter(
          place =>
            place?.id &&
            place.name &&
            Number.isFinite(place.coordinates?.latitude) &&
            Number.isFinite(place.coordinates?.longitude) &&
            Math.abs(place.coordinates.latitude) <= 90 &&
            Math.abs(place.coordinates.longitude) <= 180
        )
        .map(place => ({ ...place, observedAt: new Date().toISOString() }));
      setOriginChoices(choices);
      if (resolvingEndpoint) setEndpointResolution(choices.length ? 'IDLE' : 'FAILED');
      setOriginStatus(
        choices.length && item.before.endingEvidence?.confirmed
          ? endpointPickerChoice.current === 'SAME_AS_MEETING_POINT'
            ? 'Select the matching meeting location.'
            : 'Select the matching place to verify the saved activity endpoint.'
          : choices.length
            ? `Confirm where ${item.before.title} ends. Its meeting venue may differ from its ending point.`
            : resolvingEndpoint
              ? 'No matching activity ending places found. Search for its name or address.'
              : 'The ending location could not be verified. Choose your planned starting place by name.'
      );
    } catch (failure) {
      if (!controller.signal.aborted && originRequest.current === controller && selectedWindow.current === item.id) {
        if (resolvingEndpoint) setEndpointResolution('FAILED');
        setOriginStatus(
          `${resolvingEndpoint ? 'Activity ending-location lookup failed' : 'Starting location unresolved'}: ${failure.message}`
        );
      }
    } finally {
      if (originRequest.current === controller) {
        originRequest.current = null;
        setOriginLoading(false);
      }
    }
  }
  function openStartingPlaces() {
    if (endpointDraft) cancelEndpointEdit();
    if (originPurpose.current === 'REST') {
      originRequest.current?.abort();
      originRequest.current = null;
      setOriginLoading(false);
      setOriginChoices([]);
      setOriginQuery('');
      setChoosingRest(false);
    }
    originPurpose.current = 'ORIGIN';
    setChangingOrigin(true);
    if (explicitOrigin && !observation) {
      setOriginQuery([explicitOrigin.name, explicitOrigin.address].filter(Boolean).join(', ').slice(0, 160));
      setManualOrigin(true);
      return;
    }
    if (originRequest.current || busy || originLoading) return;
    if (
      opportunity?.before &&
      !endingLocation &&
      !opportunity.before.flight &&
      !originChoices.length &&
      !opportunity.before.endingEvidence?.reservationId
    ) {
      resolveStartingVenue(opportunity);
      return;
    }
    if (originLookupKind.current === 'MANUAL') return;
    if (
      !openEnded &&
      opportunity?.before &&
      !opportunity.before.endingEvidence?.reservationId &&
      !opportunity.before.flight &&
      !originChoices.some(place => place.id !== 'current-starting-point')
    )
      resolveStartingVenue(opportunity);
  }
  async function resolveSavedEndpoint(item, defaultOrigin = false) {
    const evidence = item.before?.endingEvidence;
    if (!evidence?.placeId) return;
    setEndpointFeedback(null);
    setEndpointResolution('RESOLVING');
    originLookupKind.current = 'SAVED_ENDPOINT';
    originRequest.current?.abort();
    const controller = new AbortController();
    originRequest.current = controller;
    setOriginLoading(true);
    setOriginStatus('Verifying the confirmed activity endpoint…');
    try {
      const response = await apiFetch(
        `/api/trips/${tripId}/reservations/${evidence.reservationId}/ending-location?version=${evidence.version}`,
        { signal: controller.signal }
      );
      const data = await response.json();
      if (!response.ok) throw new Error(problemMessage(data, 'Unable to verify the confirmed endpoint.'));
      if (controller.signal.aborted || selectedWindow.current !== item.id || originRequest.current !== controller) return;
      const place = data.place;
      if (data.version !== evidence.version || !place?.coordinates) throw new Error('Refresh the window’s endpoint evidence.');
      setEndpointResolution('IDLE');
      setEndingName(place.name);
      setEndingLocation({ coordinates: place.coordinates, source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null });
      if (defaultOrigin) {
        setLatitude(String(place.coordinates.latitude));
        setLongitude(String(place.coordinates.longitude));
        setObservation({ source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null });
        setOriginName(place.name);
      }
      setOriginStatus(
        savedEndpointChoice.current?.choice === 'SAME_AS_MEETING_POINT'
          ? 'Meeting place found on the map.'
          : 'Confirmed activity endpoint verified.'
      );
    } catch (failure) {
      if (!controller.signal.aborted && selectedWindow.current === item.id) {
        setEndpointResolution('FAILED');
        setError(failure.message);
      }
    } finally {
      if (originRequest.current === controller) {
        originRequest.current = null;
        setOriginLoading(false);
      }
    }
  }
  function openEndingPlaces(choice = endpointChoice) {
    setEndpointFeedback(null);
    if (!['SAME_AS_MEETING_POINT', 'LOCATION'].includes(choice)) {
      setError('Reload the saved ending-location choice before verifying it.');
      return;
    }
    endpointPickerChoice.current = choice;
    originPurpose.current = 'ENDPOINT';
    setChangingOrigin(true);
    setManualOrigin(false);
    setOriginChoices([]);
    setOriginSelection('');
    resolveStartingVenue(opportunity);
  }
  function cancelEndpointEdit() {
    setEndpointFeedback(null);
    originRequest.current?.abort();
    originRequest.current = null;
    endpointPickerChoice.current = null;
    originPurpose.current = 'ORIGIN';
    originLookupKind.current = null;
    setEndpointDraft(null);
    setOriginLoading(false);
    setChangingOrigin(false);
    setManualOrigin(false);
    setOriginChoices([]);
    setOriginSelection('');
    setOriginQuery('');
    setOriginStatus('');
    setError('');
    setEndpointResolution('IDLE');
  }
  function changeEndpointChoice(choice) {
    if (endpointSaving) return;
    if (choice === 'LOCATION') {
      cancelEndpointEdit();
      // Editing a shared booking fact is separate from both its saved choice and map verification.
      setEndpointDraft('LOCATION');
      endpointPickerChoice.current = 'LOCATION';
      originPurpose.current = 'ENDPOINT';
      originLookupKind.current = 'MANUAL';
      setChangingOrigin(true);
      setManualOrigin(true);
      setOriginStatus('');
    } else {
      cancelEndpointEdit();
      if (choice !== endpointChoice) saveEndingPlace(null, choice);
    }
  }
  async function saveEndingPlace(place, choice) {
    const selected = opportunity;
    const evidence = selected?.before?.endingEvidence;
    setEndpointFeedback(null);
    if (!evidence?.reservationId) {
      setEndpointFeedback({ error: true, message: 'Refresh the window to load its booking endpoint.' });
      return;
    }
    invalidateRecommendations();
    previewRequest.current?.abort();
    setWindowPreview(null);
    originRequest.current?.abort();
    const controller = new AbortController();
    originRequest.current = controller;
    setOriginLoading(true);
    setEndpointSaving(true);
    const version = requestVersion.current;
    const previousOrigin =
      explicitOrigin || observation?.source === 'DEVICE'
        ? {
            coordinates: latitude !== '' && longitude !== '' ? { latitude: Number(latitude), longitude: Number(longitude) } : null,
            observation,
            name: originName,
            explicitOrigin,
          }
        : null;
    const previousStart = requestedStart;
    let savedSuccessfully = false;
    try {
      const review = {
        choice,
        location:
          choice === 'LOCATION'
            ? { name: place.name, address: place.address, latitude: place.coordinates.latitude, longitude: place.coordinates.longitude }
            : null,
        placeId: place?.id || null,
        version: evidence.version,
      };
      const response = await apiFetch(`/api/trips/${tripId}/reservations/${evidence.reservationId}/ending-location`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify(review),
      });
      let saved;
      try {
        saved = await response.json();
      } catch {
        throw new Error(`Unable to read the ending-location response (HTTP ${response.status}). Refresh the booking before retrying.`);
      }
      if (!response.ok)
        throw new Error(
          problemMessage(
            saved,
            response.status === 409
              ? 'The ending location was not changed. Refresh the booking and try again; another update may have changed its version.'
              : `Unable to save the activity endpoint (HTTP ${response.status}).`
          )
        );
      if (controller.signal.aborted || selectedWindow.current !== selected.id || requestVersion.current !== version) return;
      savedSuccessfully = true;
      const authoritativeChoice = bookingEndpointChoice(saved);
      if (!authoritativeChoice)
        throw new Error('Endpoint saved, but its authoritative choice was not returned. Refresh the available windows.');
      savedEndpointChoice.current = {
        reservationId: evidence.reservationId,
        version: saved.endingLocationVersion,
        choice: authoritativeChoice,
        meeting: saved.structuredLocation,
      };
      setEndpointChoice(authoritativeChoice);
      setEndpointDraft(null);
      const refresh = await apiFetch(`/api/trips/${tripId}/explore/opportunities`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({ userId: Number(userId), expectedEnds: endEstimates, timeZoneClarifications, completedAt: {} }),
      });
      let fresh = await refresh.json();
      if (!refresh.ok) throw new Error(problemMessage(fresh, 'Endpoint saved; refresh the available windows.'));
      if (controller.signal.aborted || selectedWindow.current !== selected.id || requestVersion.current !== version) return;
      const window = fresh.opportunities.find(item => item.id === selected.id);
      if (!window) {
        clearSelectedWindow();
        setError('Activity ending location saved. Select a freshly calculated window.');
        return;
      }
      scheduleRevision.current = fresh.revision;
      setSchedule(fresh);
      chooseOpportunity(window, false);
      const confirmedObservation =
        place && saved.endingPlaceId === place.id
          ? { coordinates: place.coordinates, source: 'SELECTED', observedAt: place.observedAt, accuracyMeters: null }
          : null;
      // Reuse only the still-fresh picker response accepted by the versioned correction API.
      if (freshObservation(confirmedObservation)) {
        setEndingLocation(confirmedObservation);
        setEndingName(place.name);
        setEndpointResolution('IDLE');
        if (!previousOrigin) {
          setLatitude(String(place.coordinates.latitude));
          setLongitude(String(place.coordinates.longitude));
          setObservation(confirmedObservation);
          setOriginName(window.before?.endingEvidence?.name || place.name);
        }
      }
      if (previousOrigin) {
        setLatitude(previousOrigin.coordinates ? String(previousOrigin.coordinates.latitude) : '');
        setLongitude(previousOrigin.coordinates ? String(previousOrigin.coordinates.longitude) : '');
        setObservation(previousOrigin.observation);
        setOriginName(previousOrigin.name);
        setExplicitOrigin(previousOrigin.explicitOrigin);
      }
      setRequestedStart(previousStart);
      setChangingOrigin(false);
      setManualOrigin(false);
      setOriginStatus('Activity ending location saved.');
      setEndpointFeedback({ error: false, message: 'Activity ending location saved.' });
    } catch (failure) {
      if (!controller.signal.aborted && selectedWindow.current === selected.id) {
        if (!endpointDraft) {
          setEndpointResolution('FAILED');
          setEndingLocation(null);
        }
        setWindowPreview(null);
        setEndpointFeedback({
          error: true,
          message: savedSuccessfully
            ? `Activity ending location saved, but planning information needs refreshing: ${failure.message}`
            : failure.message,
        });
      }
    } finally {
      setEndpointSaving(false);
      if (originRequest.current === controller) {
        originRequest.current = null;
        setOriginLoading(false);
      }
    }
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
    if (saved.openEnded) {
      clearSelectedWindow();
      setWorkflow('OPEN_ENDED');
    } else if (unchanged) chooseOpportunity(window, false, true, initialContext);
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
      (unchanged || saved.openEnded) &&
      typeof saved.requestedStart === 'string' &&
      /^([01]\d|2[0-3]):[0-5]\d$/.test(saved.requestedStart)
    )
      setRequestedStart(saved.requestedStart);
    const origin = saved.explicitOrigin;
    if ((unchanged || saved.openEnded) && typeof origin?.name === 'string' && typeof origin.id === 'string' && validPlaceId(origin.id)) {
      const choice = {
        id: origin.id,
        name: origin.name.slice(0, 200),
        address: typeof origin.address === 'string' ? origin.address.slice(0, 500) : '',
        coordinates: origin.coordinates,
      };
      setExplicitOrigin(choice);
      setOriginName(choice.name);
      setLatitude(choice.coordinates ? String(choice.coordinates.latitude) : '');
      setLongitude(choice.coordinates ? String(choice.coordinates.longitude) : '');
      setOriginQuery([choice.name, choice.address].filter(Boolean).join(', ').slice(0, 160));
      originLookupKind.current = 'MANUAL';
      setOriginChoices([]);
      setOriginSelection('');
      setOriginStatus('Starting place selected. Fresh geographic and travel evidence will be checked when you plan.');
    }
    // Local preferences are not fresh device/provider evidence. Restoring never dispatches paid planning work.
    setObservation(null);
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
  function clearSelectedWindow() {
    setEndpointFeedback(null);
    previewAllowed.current = false;
    setExplicitOrigin(null);
    setSelectedPlaceTimezone(null);
    setEndpointDraft(null);
    setEndpointSaving(false);
    endpointPickerChoice.current = null;
    setRestLocation(null);
    setChoosingRest(false);
    setRepositioningMode('');
    setOnwardMode('');
    setTravelToRestMode('');
    invalidateRecommendations();
    selectedWindow.current = null;
    setOpportunity(null);
    setEndpointResolution('IDLE');
    setEndingLocation(null);
    setEndingName('');
    setRequestedStart('');
    originRequest.current?.abort();
    originRequest.current = null;
    originLookupKind.current = null;
    originPurpose.current = 'ORIGIN';
    setOriginLoading(false);
    setOriginQuery('');
    setOriginChoices([]);
    setOriginSelection('');
    setOriginStatus('');
    setOriginName('');
    setManualOrigin(false);
    setChangingOrigin(false);
    setObservation(null);
    setLatitude('');
    setLongitude('');
    previewRequest.current?.abort();
    setWindowPreview(null);
    contextRequest.current?.abort();
    contextRequest.current = null;
    setContextLoading(false);
    setContext(null);
    setCommitment(null);
    meetingLookupInFlight.current = false;
    setMeetingPointQuery('');
    setMeetingLookupStatus('IDLE');
    setMeetingLookupMessage('');
    setPlaceId('');
    setDestinationChoices([]);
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
      setRestLocation(null);
      setChoosingRest(false);
      setRepositioningMode('');
      setOnwardMode('');
      setTravelToRestMode('');
    }
    setExplicitOrigin(null);
    setSelectedPlaceTimezone(null);
    setEndpointDraft(null);
    setEndpointSaving(false);
    setEndpointResolution('IDLE');
    setEndingName('');
    originPurpose.current = 'ORIGIN';
    endpointPickerChoice.current = null;
    selectedWindow.current = item.id;
    setSelectedDay(windowCalendarDate(item));
    originLookupKind.current = null;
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
    setDeparture('');
    setDepartureZone(item.timeZone || '');
    setScenarioDeparture('');
    const point = item.before && !item.before.flight ? item.suggestedOrigin || item.before.coordinates || previousPoint : null;
    setOriginName(point && item.before ? item.before.locationName || item.before.title : item.before?.endingEvidence?.name || '');
    setChangingOrigin(false);
    setEndingLocation(
      point && !item.before?.originRequiresConfirmation
        ? { coordinates: point, source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null }
        : null
    );
    setRequestedStart('');
    setLatitude(point ? String(point.latitude) : '');
    setLongitude(point ? String(point.longitude) : '');
    setObservation(
      point && !item.before?.originRequiresConfirmation
        ? { source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null }
        : null
    );
    originRequest.current?.abort();
    originRequest.current = null;
    setOriginQuery('');
    setManualOrigin(false);
    setOriginSelection(point ? 'current-starting-point' : '');
    setOriginChoices(
      point
        ? [
            {
              id: 'current-starting-point',
              name: item.before.locationName || item.before.title,
              address: item.before.originRequiresConfirmation ? 'Confirm ending location' : 'Confirmed starting location',
              coordinates: point,
              attributions: [],
            },
          ]
        : []
    );
    setOriginStatus(
      point && item.before
        ? `Using the location of ${item.before.title}.`
        : item.before
          ? `Choose where you will start after ${item.before.title}; its location is missing.`
          : ''
    );
    setOriginLoading(false);
    if (point && item.before?.originRequiresConfirmation)
      setOriginStatus('Confirm that this venue is where the activity ends, or change the starting point.');
    if (!sameCommitment) {
      contextRequest.current?.abort();
      contextRequest.current = null;
      setContextLoading(false);
      meetingLookupInFlight.current = false;
      setLead('');
      setPlaceId('');
      setDestinationChoices([]);
      setDestinationLat('');
      setDestinationLng('');
      setZone('');
      setMeetingPointQuery('');
      setMeetingLookupStatus('IDLE');
      setMeetingLookupMessage('');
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
          matching ? initialContext : { status: 'DESTINATION_RESOLUTION_NEEDED', next: null, warnings: [], destinationChoices: [] }
        );
        if (matching) {
          setCommitment(initialContext.next);
          setDestinationChoices(initialContext.destinationChoices || []);
        }
      } else loadContext(bound.itineraryItemId);
    }
    const genuinelyNow =
      !item.before &&
      item.earliestStart &&
      new Date(item.earliestStart).getTime() <= Date.now() + 5000 &&
      new Date(item.latestEnd).getTime() > Date.now();
    if (restoring) setObservation(null);
    if (restoring || passive) {
      if (!item.before || item.before.flight) setOriginStatus('Choose the planned starting point for this future window.');
      return;
    }
    if (genuinelyNow) locate(false);
    else if (item.before && !point && !item.before.flight && !item.before.endingEvidence?.reservationId) resolveStartingVenue(item);
    else if (!item.before || item.before.flight) setOriginStatus('Choose the planned starting point for this future window.');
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
          throw new Error('Choose a valid IANA timezone, such as Asia/Kolkata.');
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
      // A newly interpreted boundary needs a fresh opportunity revision before Discover can use it.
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
            completedAt: Object.fromEntries(
              Object.entries(completedAt)
                .filter(([, value]) => value)
                .map(([id, value]) => [
                  id,
                  localInstant(
                    value,
                    schedule?.opportunities.find(item => String(item.before?.itineraryItemId) === id)?.before?.timeZone ||
                      timeZoneClarifications[id]
                  ),
                ])
            ),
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
    if (!searchInputs || !compareIds.length || busy || expired) return;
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
                    mode: scenarioMode,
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

  function invalidateRecommendations() {
    requestVersion.current++;
    previewRequest.current?.abort();
    previewRequest.current = null;
    setWindowPreview(current => (current?.status === 'LOADING' ? null : current));
    restRequest.current?.abort();
    restRequest.current = null;
    setRestResult(null);
    setRestBusy(false);
    setRestError('');
    setRestCandidate('');
    setChoosingRest(false);
    request.current?.abort();
    comparisonRequest.current?.abort();
    comparisonRequest.current = null;
    setComparison(null);
    setCompareIds([]);
    setSearchInputs(null);
    request.current = null;
    setBusy(false);
    setLocating(false);
    setResult(null);
    setExpired(false);
    setSearchFailure('');
    setError('');
  }
  useEffect(() => {
    if (!restResult) return;
    const timer = setTimeout(
      () => {
        setRestResult(null);
        setRestError('This rest plan expired. Reassess it before relying on the travel estimate.');
      },
      Math.max(0, Date.parse(restResult.expiresAt) - Date.now())
    );
    return () => clearTimeout(timer);
  }, [restResult]);
  function changeJourneyMode(setter, value) {
    previewAllowed.current = true;
    previewRequest.current?.abort();
    setWindowPreview(null);
    invalidateRecommendations();
    setter(value);
  }
  function changeInput(setter, value) {
    invalidateRecommendations();
    setter(value);
  }
  useEffect(
    () => () => {
      originRequest.current?.abort();
      restRequest.current?.abort();
    },
    [tripId, userId]
  );
  function clearArrivalContext() {
    previewAllowed.current = false;
    setExplicitOrigin(null);
    setSelectedPlaceTimezone(null);
    setEndpointDraft(null);
    setEndpointSaving(false);
    setEndpointFeedback(null);
    endpointPickerChoice.current = null;
    originPurpose.current = 'ORIGIN';
    setRestLocation(null);
    setChoosingRest(false);
    originRequest.current?.abort();
    originRequest.current = null;
    setOriginLoading(false);
    originLookupKind.current = null;
    setOriginQuery('');
    setOriginSelection('');
    setManualOrigin(false);
    setOriginChoices([]);
    setOriginStatus('');
    setOriginName('');
    setChangingOrigin(false);
    meetingLookupInFlight.current = false;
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
    setHoursDraft(null);
    hoursRequest.current?.abort();
    hoursRequest.current = null;
    hoursDirty.current = false;
    hoursDraftVersion.current = 0;
    setHoursSaving(false);
    setHoursFeedback(null);
    autoSelected.current = false;
    selectedWindow.current = null;
    scheduleRevision.current = null;
    setCompletedAt({});
    setOpportunity(null);
    setExpectedEndInputs({});
    setEndEstimates({});
    previewRequest.current?.abort();
    setWindowPreview(null);
    setWorkflow('AUTO');
    setDeparture('');
    setScenarioDeparture('');
    setScenarioZone('');
    setMeetingPointQuery('');
    setMeetingLookupStatus('IDLE');
    setMeetingLookupMessage('');
    setCommitment(null);
    setDestinationLat('');
    setDestinationLng('');
    setLead('');
    setZone('');
    setTimeZoneClarifications({});
    setPlaceId('');
    setDestinationChoices([]);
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
    setExplicitOrigin(null);
    setSelectedPlaceTimezone(null);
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
        setLatitude(String(position.coords.latitude));
        setLongitude(String(position.coords.longitude));
        setLocating(false);
        setOriginName('Current device location');
        if (opportunity?.before && new Date(opportunity.earliestStart).getTime() <= Date.now())
          setEndingLocation({
            coordinates: { latitude: position.coords.latitude, longitude: position.coords.longitude },
            source: 'DEVICE',
            observedAt: new Date(position.timestamp).toISOString(),
            accuracyMeters: position.coords.accuracy,
          });
        setObservation({
          source: 'DEVICE',
          observedAt: new Date(position.timestamp).toISOString(),
          accuracyMeters: position.coords.accuracy,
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
  async function explore(event, more = false) {
    event.preventDefault();
    if (request.current || contextLoading) return;
    contextRequest.current?.abort();
    previewRequest.current?.abort();
    // A continuation can share earlier cards only while their effective start is still usable.
    const sameStart = more && result && searchInputs?.departureAt && Date.parse(searchInputs.departureAt) > Date.now() + 5000;
    const prior = sameStart ? result : null;
    const priorInputs = sameStart ? searchInputs : null;
    invalidateRecommendations();
    setBusy(true);
    const version = requestVersion.current;
    const controller = new AbortController();
    request.current = controller;
    const timer = setTimeout(() => controller.abort(), 75000);
    try {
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
      const override =
        !openEnded && commitment && (destinationLat !== '' || lead !== '' || placeId !== '' || zone !== '')
          ? {
              itineraryItemId: commitment.itineraryItemId,
              destination: destinationLat === '' ? null : { latitude: Number(destinationLat), longitude: Number(destinationLng) },
              timeZone: zone || null,
              arrivalLeadMinutes: lead === '' ? null : Number(lead),
              placeId: placeId || null,
            }
          : null;
      const inputs = {
        userId: Number(userId),
        ...originForPlanning(),
        startContext: {
          precedingItemId: !openEnded ? opportunity?.before?.itineraryItemId || null : null,
          endpointReference:
            !openEnded && opportunity?.before?.endingEvidence
              ? {
                  reservationId: opportunity.before.endingEvidence.reservationId,
                  placeId: opportunity.before.endingEvidence.placeId,
                  version: opportunity.before.endingEvidence.version,
                }
              : null,
          endingLocation: !openEnded ? endingLocation : null,
          delayMinutes: 0,
          requestedAt: requestedStartInstant,
        },
        workflow: openEnded ? 'OPEN_ENDED' : workflow,
        continuation: prior?.discovery?.continuation || null,
        evaluatedPlaceIds: prior?.discovery?.evaluatedPlaceIds || [],
        mode,
        ...journeyOverrides,
        preference,
        intent: intent || null,
        minimumVisitMinutes: minimum === '' ? null : Number(minimum),
        scheduleTimeZone: null,
        commitmentOverride: override,
        opportunity:
          !openEnded && opportunity
            ? {
                id: opportunity.id,
                revision: schedule.revision,
                expectedEnds: endEstimates,
                completedAt: Object.fromEntries(
                  Object.entries(completedAt)
                    .filter(([, value]) => value)
                    .map(([id, value]) => [
                      id,
                      localInstant(
                        value,
                        schedule?.opportunities.find(item => String(item.before?.itineraryItemId) === id)?.before?.timeZone ||
                          timeZoneClarifications[id]
                      ),
                    ])
                ),
              }
            : null,
        departureAt:
          !openEnded && opportunity ? new Date(Math.max(Date.now(), new Date(opportunity.earliestStart).getTime())).toISOString() : null,
        timeZoneClarifications: Object.entries(timeZoneClarifications).map(([id, timeZone]) => ({ itineraryItemId: Number(id), timeZone })),
      };
      if (priorInputs) {
        // departureAt is the free-window departure, while requestedAt is the selected-origin start.
        // Passing the effective start as departureAt would apply repositioning a second time.
        delete inputs.location;
        delete inputs.originPlaceId;
        Object.assign(inputs, originForPlanning(priorInputs));
        inputs.mode = priorInputs.mode;
        if (priorInputs.repositioningMode) inputs.repositioningMode = priorInputs.repositioningMode;
        else delete inputs.repositioningMode;
        if (priorInputs.onwardMode) inputs.onwardMode = priorInputs.onwardMode;
        else delete inputs.onwardMode;
        inputs.preference = priorInputs.preference;
        inputs.intent = priorInputs.intent;
        inputs.minimumVisitMinutes = priorInputs.minimumVisitMinutes;
        inputs.workflow = priorInputs.workflow;
        inputs.opportunity = priorInputs.opportunity;
        inputs.commitmentOverride = priorInputs.commitmentOverride;
        inputs.timeZoneClarifications = priorInputs.timeZoneClarifications;
        inputs.startContext = { ...priorInputs.startContext, requestedAt: priorInputs.departureAt };
      }
      const response = await apiFetch(`/api/trips/${tripId}/explore`, {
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
      const resolvedInputs =
        data.locationFresh && freshObservation(data.location) ? planningContext({ ...inputs, location: data.location }) : inputs;
      setSearchInputs({
        ...resolvedInputs,
        departureAt: data.explorationStart?.explorationAt || inputs.departureAt,
        workflow: data.contextStatus === 'OPEN_ENDED' ? 'OPEN_ENDED' : inputs.workflow,
      });
      const sameEvaluationStart =
        prior &&
        sameModes(effectiveModes(inputs), effectiveModes(priorInputs)) &&
        data.explorationStart?.explorationAt &&
        Date.parse(data.explorationStart.explorationAt) === Date.parse(priorInputs.departureAt);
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
  const startZone = openEnded ? departureZone || Intl.DateTimeFormat().resolvedOptions().timeZone : opportunity?.timeZone;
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
  /**
   * One short sentence saying why the Find button cannot be pressed yet, or '' when it can (or when it is simply busy
   * working). It checks the same things the button checks, most important first, so the person is never left guessing.
   */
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
  const hasRecommendations = result && [...result.feasible, ...result.conditional, ...(result.openEnded || [])].length > 0;
  const contextStatus = result?.contextStatus || context?.status;
  const contextWarnings = result?.warnings || context?.warnings || [];
  const resolutionNeeded =
    !openEnded &&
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
  function candidateCard(candidate) {
    const id = candidate.place.id;
    return (
      <ExploreRecommendationCard
        key={id}
        candidate={candidate}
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
  const locationSearch = (
    <>
      <label className="explore-field">
        {endpointDraft ? 'Where does this activity end?' : sameMeetingPicker ? 'Meeting location name or address' : 'Place name or address'}
        <input
          value={originQuery}
          placeholder={endpointDraft ? 'Enter place name or address' : undefined}
          disabled={endpointSaving}
          maxLength={160}
          onChange={event => {
            originRequest.current?.abort();
            originRequest.current = null;
            setOriginLoading(false);
            originLookupKind.current = 'MANUAL';
            setOriginQuery(event.target.value);
            if (endpointDraft || sameMeetingPicker) {
              setOriginSelection('');
              setOriginChoices([]);
            }
            setOriginStatus('');
          }}
          onKeyDown={event => {
            if (event.key === 'Enter') {
              event.preventDefault();
              if (originQuery.trim().length >= 2) findOrigins();
            }
          }}
        />
      </label>
      <button
        type="button"
        onClick={findOrigins}
        disabled={busy || !userId || originQuery.trim().length < 2 || originLoading || endpointSaving}
      >
        {endpointDraft || sameMeetingPicker
          ? originLoading && !endpointSaving
            ? 'Finding location…'
            : 'Find location'
          : originPurpose.current === 'ENDPOINT'
            ? 'Find activity ending place'
            : 'Find starting place'}
      </button>
    </>
  );
  const locationPicker = (
    <>
      {endpointDraft && locationSearch}
      {originPurpose.current !== 'ENDPOINT' && (
        <button type="button" onClick={locate} disabled={busy || locating}>
          {locating
            ? 'Getting your location…'
            : observation?.source === 'DEVICE'
              ? 'Refresh my current location'
              : 'Use my current location'}
        </button>
      )}
      {!userId && <p role="status">Select a traveler from this trip before searching for a starting place.</p>}
      {originStatus && <p role="status">{originStatus}</p>}
      {((!endpointDraft && originLoading) || originChoices.length > 0) && (
        <label className="explore-field">
          {endpointDraft ? 'Matching locations' : originPurpose.current === 'ENDPOINT' ? 'Activity ending place' : 'Starting place'}
          <select
            value={originSelection}
            disabled={busy || originLoading || endpointSaving}
            onFocus={() => {
              if (originPurpose.current !== 'ENDPOINT') openStartingPlaces();
            }}
            onPointerDown={() => {
              if (originPurpose.current !== 'ENDPOINT') openStartingPlaces();
            }}
            onChange={event => {
              const place = originChoices.find(item => item.id === event.target.value);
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
              setExplicitOrigin(
                place.id === 'current-starting-point'
                  ? null
                  : { id: place.id, name: place.name, address: place.address, coordinates: place.coordinates }
              );
              // This provider result already requests an IANA zone; never infer one from a city or device.
              setSelectedPlaceTimezone({ zone: placeTimezone(place.timeZone), name: place.name });
              setOriginSelection(place.id);
              setLatitude(String(place.coordinates.latitude));
              setLongitude(String(place.coordinates.longitude));
              setObservation({ source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null });
              setOriginStatus(`Starting from ${place.name}.`);
              setOriginName(place.name);
              setChangingOrigin(false);
              setManualOrigin(false);
            }}
          >
            <option value="">
              {originLoading
                ? originPurpose.current === 'ENDPOINT'
                  ? 'Loading activity ending places…'
                  : 'Loading starting places…'
                : originChoices.length
                  ? originPurpose.current === 'ENDPOINT'
                    ? endpointPickerChoice.current === 'SAME_AS_MEETING_POINT'
                      ? 'Select the matching meeting location'
                      : 'Select the activity ending place'
                    : 'Choose your starting place'
                  : originStatus
                    ? 'No selectable places — see the message above'
                    : originPurpose.current === 'ENDPOINT'
                      ? 'No activity ending place yet'
                      : 'No starting place yet — choose one below'}
            </option>
            {originChoices.map(place => (
              <option key={place.id} value={place.id}>
                {place.name} — {place.address}
              </option>
            ))}
          </select>
        </label>
      )}
      {originChoices.some(place => place.id !== 'current-starting-point') && (
        <>
          <p className="explore-google" translate="no">
            Google Maps
          </p>
          <p className="explore-attribution">{attribution(originChoices.flatMap(place => place.attributions || []))}</p>
        </>
      )}
      {!endpointDraft && originPurpose.current === 'ENDPOINT' && (
        <button type="button" onClick={() => setManualOrigin(!manualOrigin)}>
          {manualOrigin ? 'Close manual place search' : 'Search by name or address'}
        </button>
      )}
      {!endpointDraft && manualOrigin && locationSearch}
    </>
  );

  const meetingMatches = (
    <div aria-label="Matching booking meeting locations">
      {originStatus && <p role="status">{originStatus}</p>}
      {originChoices.length > 0 && (
        <>
          <p className="explore-muted">Confirm the actual meeting/entry point. A venue listing may not identify a named entrance.</p>
          <ul>
            {originChoices.map(place => (
              <li key={place.id}>
                <strong>{place.name}</strong>
                {place.address && <p>{place.address}</p>}
                <button
                  type="button"
                  disabled={busy || originLoading || endpointSaving}
                  onClick={() => saveEndingPlace(place, 'SAME_AS_MEETING_POINT')}
                >
                  Confirm {place.name}
                </button>
              </li>
            ))}
          </ul>
          <p className="explore-google" translate="no">
            Google Maps
          </p>
          <p className="explore-attribution">{attribution(originChoices.flatMap(place => place.attributions || []))}</p>
        </>
      )}
      {manualOrigin ? (
        locationSearch
      ) : (
        <button
          type="button"
          disabled={busy || originLoading || endpointSaving}
          onClick={() => {
            setManualOrigin(true);
            setOriginQuery('');
            setOriginChoices([]);
            setOriginStatus('');
          }}
        >
          Search for another match
        </button>
      )}
    </div>
  );

  return (
    <section className="content-section explore">
      <div className="explore-intro">
        <h2>Make the most of your free time</h2>
        <p className="explore-muted">Discover worthwhile places, with or without a next commitment.</p>
      </div>
      {planAdded && (
        <p className="explore-notice" role="status">
          {planAdded}
        </p>
      )}
      <form onSubmit={explore}>
        <section className="explore-card" aria-labelledby="opportunities-title">
          <h3 id="opportunities-title">1. Your available time</h3>
          <label className="explore-field explore-traveler">
            Traveler
            <select
              required
              value={userId}
              onChange={event => {
                changeInput(setUserId, event.target.value);
                clearArrivalContext();
                setObservation(null);
                setLatitude('');
                setLongitude('');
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
          {!openEnded && (
            <>
              <label className="explore-field">
                Trip day
                <select
                  value={selectedDay}
                  onChange={event => {
                    const date = event.target.value;
                    const next =
                      schedule?.opportunities.find(item => windowCalendarDate(item) === date && selectableWindow(item)) ||
                      schedule?.opportunities.find(item => windowCalendarDate(item) === date && inspectableWindow(item));
                    selectWindow(next, date);
                  }}
                >
                  <option value="">Choose a day</option>
                  {tripDays.map(date => (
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
                  onChange={event => selectWindow(schedule?.opportunities.find(item => item.id === event.target.value))}
                >
                  <option value="">Choose an available window</option>
                  {(schedule?.opportunities || [])
                    .filter(item => windowCalendarDate(item) === selectedDay)
                    .map(item => (
                      <option
                        key={item.id}
                        value={item.id}
                        title={[item.before?.title, windowCommitment(item)?.title].filter(Boolean).join(' → ')}
                        disabled={!inspectableWindow(item)}
                      >
                        {calendarTime(item.earliestStart, item.localEarliestStart, item.timeZone, {
                          ...(item.overnight ? { month: 'short', day: 'numeric' } : {}),
                          hour: 'numeric',
                          minute: '2-digit',
                        })}
                        –
                        {calendarTime(displayWindowEnd(item), item.localLatestEnd, item.timeZone, {
                          ...(item.overnight ? { month: 'short', day: 'numeric' } : {}),
                          hour: 'numeric',
                          minute: '2-digit',
                        })}
                        {windowCalendarDate(item) !== item.localDate ? ` · Continuation from ${formatDay(item.localDate)} exploration hours` : ''}
                        {item.before ? ` · After ${shortActivity(item.before.title)}` : ''}
                        {windowCommitment(item)
                          ? `${item.before ? ' →' : ' · Before'} ${shortActivity(windowCommitment(item).title)}`
                          : ''}
                        {item.status === 'ESTIMATED_AVAILABILITY'
                          ? ' · Estimated availability'
                          : item.status === 'CALENDAR_NEEDS_TIMEZONE'
                            ? ' · Timezone needed'
                            : !selectableWindow(item)
                              ? ' · Expected end / clarification needed'
                              : ''}
                      </option>
                    ))}
                </select>
              </label>
              {selectedDay && schedule && !schedule.opportunities.some(item => windowCalendarDate(item) === selectedDay) && (
                <p className="explore-muted">No remaining window starts on this day.</p>
              )}
              {opportunity && windowCalendarDate(opportunity) !== opportunity.localDate && (
                <p className="explore-muted">
                  Continuation of the {formatDay(opportunity.localDate)} exploration period. Its original hours and planning boundaries still apply.
                </p>
              )}
              {schedule?.opportunities.some(
                item => windowCalendarDate(item) === selectedDay && item.status === 'CALENDAR_NEEDS_TIMEZONE'
              ) && (
                <p className="explore-muted">
                  Choose and save this day's exploration timezone before checking routes. Your device location does not set it.
                  {hoursDraft && String(actorId) === userId ? (
                    <button
                      type="button"
                      onClick={() => {
                        // Open the existing settings; nothing is inferred or saved by this action.
                        hoursPanel.current.open = true;
                        hoursPanel.current
                          .querySelector(hoursDraft.overrides?.[selectedDay] ? '[data-day-timezone]' : '[data-exploration-timezone]')
                          ?.focus();
                      }}
                    >
                      Set exploration timezone
                    </button>
                  ) : (
                    ' The selected traveler can update their exploration hours.'
                  )}
                </p>
              )}
              {hoursDraft && String(actorId) === userId && (
                <details ref={hoursPanel} className="explore-details">
                  <summary>Exploration hours</summary>
                  <p className="explore-muted">
                    Personal preferences. Day end means stop exploring; bookings stay unchanged. To end after midnight, select the next-day
                    checkbox.
                  </p>
                  {schedule?.hours && (
                    <p className="explore-muted">
                      Saved default: {schedule.hours.dayStart.slice(0, 5)}–{schedule.hours.dayEnd.slice(0, 5)}
                      {schedule.hours.endDayOffset === 1 ? ' (next day)' : ''} ·{' '}
                      {schedule.hours.timeZone || 'Timezone derived from scheduled activities'}
                    </p>
                  )}
                  <fieldset disabled={hoursSaving} style={{ border: 0, padding: 0, margin: 0 }}>
                    <label className="explore-field">
                      Default day start
                      <input type="time" value={hoursDraft.dayStart} onChange={event => editHours('dayStart', event.target.value)} />
                    </label>
                    <label className="explore-field">
                      Default day end
                      <input type="time" value={hoursDraft.dayEnd} onChange={event => editHours('dayEnd', event.target.value)} />
                    </label>
                    <label>
                      <input
                        type="checkbox"
                        checked={hoursDraft.endDayOffset === 1}
                        onChange={event => editHours('endDayOffset', event.target.checked ? 1 : 0)}
                      />{' '}
                      Default end is next day
                    </label>
                    <label className="explore-field">
                      Exploration timezone
                      <select
                        data-exploration-timezone
                        value={hoursDraft.timeZone || ''}
                        onChange={event => editHours('timeZone', event.target.value || null)}
                      >
                        <option value="">Choose a timezone (or use verified schedule context)</option>
                        {[...new Set([...explorationTimezones, ...(hoursDraft.timeZone ? [hoursDraft.timeZone] : [])])].map(name => (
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
                        value={hoursDraft.minimumRestMinutes / 60}
                        onChange={event => editHours('minimumRestMinutes', Number(event.target.value) * 60)}
                      />
                    </label>
                    {selectedDay && (
                      <>
                        <label>
                          <input
                            type="checkbox"
                            checked={!!hoursDraft.overrides?.[selectedDay]}
                            onChange={event => {
                              const overrides = { ...hoursDraft.overrides };
                              if (event.target.checked)
                                overrides[selectedDay] = {
                                  dayStart: hoursDraft.dayStart,
                                  dayEnd: hoursDraft.dayEnd,
                                  endDayOffset: hoursDraft.endDayOffset,
                                  timeZone: opportunity?.timeZone || hoursDraft.timeZone,
                                };
                              else delete overrides[selectedDay];
                              editHours('overrides', overrides);
                            }}
                          />{' '}
                          Different hours on {selectedDay}
                        </label>
                        {hoursDraft.overrides?.[selectedDay] && (
                          <>
                            <label className="explore-field">
                              This day's start
                              <input
                                type="time"
                                value={hoursDraft.overrides[selectedDay].dayStart}
                                onChange={event => editDayHours('dayStart', event.target.value)}
                              />
                            </label>
                            <label className="explore-field">
                              This day's end
                              <input
                                type="time"
                                value={hoursDraft.overrides[selectedDay].dayEnd}
                                onChange={event => editDayHours('dayEnd', event.target.value)}
                              />
                            </label>
                            <label>
                              <input
                                type="checkbox"
                                checked={hoursDraft.overrides[selectedDay].endDayOffset === 1}
                                onChange={event => editDayHours('endDayOffset', event.target.checked ? 1 : 0)}
                              />{' '}
                              End on the following date
                            </label>
                            <label className="explore-field">
                              This day's timezone
                              <select
                                data-day-timezone
                                value={hoursDraft.overrides[selectedDay].timeZone || ''}
                                onChange={event => editDayHours('timeZone', event.target.value || null)}
                              >
                                <option value="">Use default exploration timezone</option>
                                {[
                                  ...new Set([
                                    ...explorationTimezones,
                                    ...(hoursDraft.overrides[selectedDay].timeZone ? [hoursDraft.overrides[selectedDay].timeZone] : []),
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
                  <button type="button" disabled={hoursSaving} onClick={saveHours}>
                    {hoursSaving ? 'Saving…' : 'Save exploration hours'}
                  </button>
                  {hoursFeedback && (
                    <p
                      role={hoursFeedback.error ? 'alert' : 'status'}
                      className={hoursFeedback.error ? 'status-message error' : 'explore-muted'}
                    >
                      {hoursFeedback.message}
                    </p>
                  )}
                </details>
              )}
              {opportunity?.reasons
                ?.filter(reason => reason.includes('potential rest/preparation'))
                .map(reason => (
                  <p key={reason} className="explore-muted">
                    {reason}
                  </p>
                ))}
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
                      label={`Expected end of ${opportunity.before.title}`}
                      value={expectedEndInputs[opportunity.before.itineraryItemId] || ''}
                      onChange={value => {
                        invalidateRecommendations();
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
                  {item.title}: its scheduled timezone still needs item-specific clarification below. Setting exploration hours will not
                  change this booking.
                </p>
              ))}
              {opportunity?.before && !opportunity.before.timeZone && (
                <label className="explore-field">
                  Previous activity timezone
                  <input
                    value={timeZoneClarifications[opportunity.before.itineraryItemId] || ''}
                    onChange={event => {
                      invalidateRecommendations();
                      setTimeZoneClarifications(current => ({ ...current, [opportunity.before.itineraryItemId]: event.target.value }));
                    }}
                    placeholder="e.g. Europe/Rome"
                  />
                </label>
              )}
              {opportunity?.before && !opportunity.before.timeZone && opportunity.before.localEnd && (
                <button type="button" onClick={() => loadOpportunities()}>
                  Use timezone for this window
                </button>
              )}
              {opportunity?.status === 'CALENDAR_NEEDS_TIMEZONE' &&
                opportunity.reasons?.some(reason => reason.startsWith('Resolve the timezone')) && (
                  <p role="status">{opportunity.reasons.find(reason => reason.startsWith('Resolve the timezone'))}</p>
                )}
              {opportunity?.status === 'ESTIMATED_AVAILABILITY' && (
                <p className="explore-muted">Availability depends on your expected activity end.</p>
              )}
              {opportunity?.status === 'CALENDAR_NEEDS_TIMEZONE' &&
                !opportunity.reasons?.some(reason => reason.startsWith('Resolve the timezone')) && (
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
          )}
          {openEnded && <p>Explore without a scheduled deadline. Existing commitments are not checked in this mode.</p>}
        </section>
        {!openEnded && endpointEvidence?.reservationId && (
          <section className="explore-card" aria-label="Previous activity">
            <h3>Previous activity</h3>
            <p>
              <strong>{opportunity.before.title}</strong> · Ends{' '}
              {calendarTime(opportunity.before.end, opportunity.before.localEnd, opportunity.before.timeZone)}
            </p>
            <p className="explore-muted">Where this activity finishes. The original booking stays in Travel Documents.</p>
            <p>
              Activity ends at:{' '}
              {endpointConfirmed
                ? (sameMeetingEndpoint
                    ? endpointEvidence.name || endpointEvidence.address || endingName
                    : endingName || endpointEvidence.name || endpointEvidence.address) || 'Confirmed endpoint'
                : 'Not confirmed'}
            </p>
            <fieldset className="explore-endpoint-options">
              <legend>Where does this activity end?</legend>
              {[
                ['UNKNOWN', 'I do not know yet'],
                ['SAME_AS_MEETING_POINT', sameAsMeetingLabel],
                ['LOCATION', 'Somewhere else'],
              ].map(([choice, label]) => (
                <label key={choice}>
                  <input
                    type="radio"
                    name="activity-ending-location"
                    value={choice}
                    checked={(endpointDraft || endpointChoice) === choice}
                    disabled={busy || endpointSaving}
                    onChange={() => changeEndpointChoice(choice)}
                    onClick={() => {
                      if (endpointChoice === choice && choice === 'LOCATION' && !endpointDraft) changeEndpointChoice(choice);
                    }}
                  />
                  {label}
                </label>
              ))}
            </fieldset>
            {!endpointDraft && !sameMeetingPicker && endpointConfirmed && !endpointReady && (
              <button
                className="explore-origin-action"
                type="button"
                disabled={busy || originLoading || endpointChoiceStatus !== 'READY'}
                onClick={() =>
                  sameMeetingEndpoint && endpointIdentityKnown && endpointState === 'RESOLUTION_FAILED'
                    ? resolveSavedEndpoint(opportunity, !originSelected)
                    : openEndingPlaces()
                }
              >
                {sameMeetingEndpoint
                  ? endpointEvidence.placeId
                    ? endpointState === 'RESOLUTION_FAILED'
                      ? 'Retry saved meeting location'
                      : 'Change map match'
                    : 'Find matching meeting locations'
                  : 'Resolve activity ending location'}
              </button>
            )}
            {endpointChoiceStatus === 'LOADING' && <p role="status">Loading the saved ending-location choice…</p>}
            {!endpointDraft && endpointReady && sameMeetingEndpoint && (
              <p className="explore-muted">Meeting place found on the map.</p>
            )}
            {!endpointDraft && (endingNotReady || (endpointIdentityKnown && !endpointReady)) && <p role="status">{endpointRequirement}</p>}
            {originPurpose.current === 'ENDPOINT' &&
              (changingOrigin || manualOrigin) &&
              (sameMeetingPicker ? meetingMatches : locationPicker)}
            {endpointDraft && (
              <>
                <button
                  type="button"
                  disabled={
                    busy ||
                    originLoading ||
                    endpointSaving ||
                    endpointChoiceStatus === 'LOADING' ||
                    endpointChoiceStatus === 'ERROR' ||
                    !originChoices.some(place => place.id === originSelection && place.coordinates)
                  }
                  onClick={() =>
                    saveEndingPlace(
                      originChoices.find(place => place.id === originSelection),
                      'LOCATION'
                    )
                  }
                >
                  {endpointSaving ? 'Saving ending location…' : 'Confirm ending location'}
                </button>
                <button type="button" disabled={endpointSaving} onClick={cancelEndpointEdit}>
                  Cancel
                </button>
              </>
            )}
            {endpointFeedback && (
              <p
                className={endpointFeedback.error ? 'status-message error' : 'explore-endpoint-success'}
                role={endpointFeedback.error ? 'alert' : 'status'}
              >
                {endpointFeedback.message}
              </p>
            )}
          </section>
        )}
        <section className="explore-card" aria-labelledby="explore-location-title">
          <h3 id="explore-location-title">2. Your exploration starting point</h3>
          {!openEnded && !opportunity && (
            <p className="explore-muted">You can choose a starting place now. Select a verified window before planning routes.</p>
          )}
          <>
            <div className="explore-origin-summary">
              <div>
                <strong>{originName ? `Starting from ${originName}.` : 'Starting point not selected'}</strong>
                <p
                  className="explore-muted"
                  title={
                    observation
                      ? `${time(observation.observedAt)}${
                          observation.accuracyMeters != null ? ` · accuracy ${Math.round(observation.accuracyMeters)} metres` : ''
                        }`
                      : undefined
                  }
                >
                  {displayObservation
                    ? displayObservation.source === 'DEVICE'
                      ? 'Device location'
                      : 'Confirmed starting point'
                    : selectedOriginPlaceId
                      ? 'Starting place selected · map identity saved; travel needs verification'
                      : 'Starting point needs confirmation'}
                </p>
              </div>
              <button type="button" className="explore-origin-action" onClick={openStartingPlaces}>
                {originSelected ? 'Change starting point' : 'Confirm starting point'}
              </button>
            </div>
            {result && !result.locationFresh && (
              <p className="explore-notice">The starting point is stale or imprecise. Change or reconfirm it before searching.</p>
            )}
            {result && !result.locationFresh && observation?.source === 'SELECTED' && (
              <button
                type="button"
                onClick={() => {
                  invalidateRecommendations();
                  setObservation({ ...observation, observedAt: new Date().toISOString() });
                }}
              >
                Reconfirm planned starting point
              </button>
            )}
            <button
              type="button"
              onClick={() => {
                // Manual search never starts a device lookup or resolves an itinerary venue first.
                originPurpose.current = 'ORIGIN';
                setChangingOrigin(true);
                setManualOrigin(!manualOrigin);
              }}
            >
              {manualOrigin ? 'Close manual place search' : 'Search by name or address'}
            </button>
            {originPurpose.current === 'ORIGIN' && (changingOrigin || manualOrigin) && locationPicker}
            {selectedPlaceTimezone && (
              <p role="status">
                {selectedPlaceTimezone.zone
                  ? `Selected place timezone: ${selectedPlaceTimezone.zone}.`
                  : 'The selected place did not provide a reliable timezone. Choose the timezone in Exploration hours.'}
                {selectedPlaceTimezone.zone &&
                  (hoursDraft?.overrides?.[selectedDay]?.timeZone || hoursDraft?.timeZone) &&
                  (hoursDraft.overrides?.[selectedDay]?.timeZone || hoursDraft.timeZone) !== selectedPlaceTimezone.zone &&
                  ' This differs from your exploration timezone; your explicit setting has not been changed.'}
                {!openEnded && hoursDraft && String(actorId) === userId && (
                  <button
                    type="button"
                    onClick={() => {
                      if (selectedPlaceTimezone.zone) {
                        if (hoursDraft.overrides?.[selectedDay]) editDayHours('timeZone', selectedPlaceTimezone.zone);
                        else editHours('timeZone', selectedPlaceTimezone.zone);
                      }
                      hoursPanel.current.open = true;
                      hoursPanel.current
                        .querySelector(hoursDraft.overrides?.[selectedDay] ? '[data-day-timezone]' : '[data-exploration-timezone]')
                        ?.focus();
                    }}
                  >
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
                  {endingName || endpointEvidence?.name || endpointEvidence?.address || 'Activity ending location'} →{' '}
                  {originName || 'Your exploration starting point'}
                </p>
                {Number.isFinite(Date.parse(startPlan.repositioning.arrivalAt) - Date.parse(startPlan.repositioning.departureAt)) &&
                Date.parse(startPlan.repositioning.arrivalAt) >= Date.parse(startPlan.repositioning.departureAt) ? (
                  <p>
                    {Math.ceil(
                      (Date.parse(startPlan.repositioning.arrivalAt) - Date.parse(startPlan.repositioning.departureAt)) / 60000
                    )}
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
              <p role="status">Confirm where {opportunity.before.title} ends before choosing a different starting point.</p>
            )}
            {earliestStart && <p className="explore-muted">Earliest feasible start: {time(earliestStart, opportunity?.timeZone)}.</p>}
          </>
        </section>
        <section className="explore-card">
          <h3>3. Next commitment</h3>
          {!openEnded && !opportunity && dayCommitment && (
            <div role="status">
              <p className="explore-commitment-name">Next commitment: {dayCommitment.title}</p>
              <p>Starts: {calendarTime(dayCommitment.startsAt, dayCommitment.scheduledLocalStart, dayCommitment.timeZone)}</p>
              {dayCommitment.requiredArrivalAt && <p>Required arrival: {time(dayCommitment.requiredArrivalAt, dayCommitment.timeZone)}</p>}
              <p className="explore-muted">
                This activity remains in your schedule even when no exploration window remains. Select an available window to plan around
                its own boundary.
              </p>
            </div>
          )}
          {!openEnded && opportunity && commitment ? (
            <>
              {windowCommitment(opportunity) &&
                modeOverride('Travel to next booking', onwardMode, value => changeJourneyMode(setOnwardMode, value))}
              <p className="explore-commitment-name">
                {opportunity ? 'Next boundary: ' : 'Next commitment: '}
                {commitment.title}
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
                          ? 'Destination lookup is unavailable.'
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
                    Confirm timezone for {commitment.title}
                    <input
                      value={zone}
                      list="explore-timezones"
                      placeholder="e.g. Europe/Rome"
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
              {resolutionNeeded && (
                <>
                  <button
                    type="button"
                    onClick={() => {
                      clearSelectedWindow();
                      setWorkflow('OPEN_ENDED');
                    }}
                  >
                    Explore without this deadline
                  </button>
                  <p className="explore-muted">These places will not be verified to fit before this activity.</p>
                </>
              )}
            </>
          ) : (
            <p className="explore-muted">
              {openEnded
                ? 'Choose an origin and interests to discover places without a commitment deadline.'
                : contextLoading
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
                            ? 'No next scheduled commitment. Choose open-ended discovery to explore without a deadline.'
                            : userId
                              ? 'Select an available window to see its next commitment. ' +
                                'Activities outside your exploration hours remain in your schedule.'
                              : 'Select your traveler to load the next assigned commitment before searching.'}
            </p>
          )}
          {!openEnded && opportunity?.after && !windowCommitment(opportunity) && (
            <p className="explore-muted">
              Next scheduled activity outside this window: {opportunity.after.title} ·{' '}
              {calendarTime(opportunity.after.start, opportunity.after.localStart, opportunity.after.timeZone, {
                month: 'short',
                day: 'numeric',
                hour: 'numeric',
                minute: '2-digit',
              })}
              . It does not extend your saved exploration hours.
            </p>
          )}
          {userId && !contextLoading && !opportunity && (
            <button type="button" onClick={() => loadOpportunities(true, null, true)}>
              {availabilityFailed || !scheduleContext ? 'Retry availability' : 'Refresh availability'}
            </button>
          )}
          {userId && !contextLoading && context?.status === 'DESTINATION_LOOKUP_UNAVAILABLE' && windowCommitment(opportunity) && (
            <button type="button" onClick={() => loadContext(windowCommitment(opportunity).itineraryItemId)}>
              Retry commitment lookup
            </button>
          )}

          {openEnded && commitment && <p className="explore-muted">This search does not enforce arrival before {commitment.title}.</p>}
        </section>
        <section className="explore-card">
          <h3>4. What would you like to do?</h3>
          <label className="explore-field explore-full-width">
            Activity preference <span>Optional</span>
            <select
              value={preference}
              onChange={event => {
                changeInput(setPreference, event.target.value);
                setIntent('');
              }}
            >
              {Object.entries({
                ANYTHING: openEnded ? 'Anything worthwhile' : 'Anything that fits',
                CULTURE: 'Museums / Culture',
                FOOD: 'Food / Coffee',
                SHOPPING: 'Shopping',
                OUTDOORS: 'Outdoors',
                SIGHTSEEING: 'Sightseeing',
                RELAXATION: 'Relaxation',
                ENTERTAINMENT: 'Entertainment',
              }).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          {preference === 'SHOPPING' && (
            <label className="explore-field">
              Shopping intent <span>Optional</span>
              <select value={intent} onChange={event => changeInput(setIntent, event.target.value)}>
                <option value="">All shopping</option>
                {Object.entries({
                  MALLS: 'Malls',
                  LOCAL_MARKETS: 'Local markets',
                  FASHION: 'Fashion',
                  ELECTRONICS: 'Electronics',
                  BOOKS_STATIONERY: 'Books / stationery',
                }).map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
          )}
        </section>
        <section className="explore-card">
          <h3>5. Travel mode</h3>
          <label className="explore-field">
            Travel mode
            <select value={mode} onChange={event => changeJourneyMode(setMode, event.target.value)}>
              <option value="WALK">Walking</option>
              <option value="DRIVE">Driving</option>
              <option value="TRANSIT">Transit</option>
            </select>
          </label>
        </section>
        <details className="explore-card explore-details">
          <summary>6. More options</summary>
          <label className="explore-field">
            Exploration mode
            <select
              value={workflow}
              onChange={event => {
                clearSelectedWindow();
                setWorkflow(event.target.value);
                setScenarioLead('');
                if (event.target.value !== 'OPEN_ENDED') loadContext();
              }}
            >
              <option value="AUTO">Automatic · plan around a commitment when available</option>
              <option value="COMMITMENT_AWARE">Commitment-aware · check a bounded schedule</option>
              <option value="OPEN_ENDED">Open-ended · discover without a deadline</option>
            </select>
          </label>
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
          {!openEnded && windowCommitment(opportunity) && (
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
        <div className="explore-search">
          <h3>7. Find places that fit</h3>
          <button
            className="explore-primary"
            disabled={
              endingNotReady ||
              !validRequestedStart ||
              (needsAdjustedStart && !startTimeSupported) ||
              commitmentNotReady ||
              busy ||
              contextLoading ||
              locating ||
              !userId ||
              !originSelected ||
              (!openEnded && (!opportunity || !selectableWindow(opportunity)))
            }
            type="submit"
          >
            {busy
              ? comparisonRequest.current
                ? 'Comparing plans…'
                : 'Finding options…'
              : openEnded
                ? 'Discover places'
                : 'Find places that fit'}
          </button>
          {whyFindIsOff && <p className="explore-muted" role="status" data-testid="find-disabled-reason">{whyFindIsOff}</p>}
          <p className="explore-muted">
            {openEnded
              ? 'Outbound travel and opening-hours evidence; no arrival deadline.'
              : opportunity && !windowCommitment(opportunity)
                ? 'Travel and opening hours are checked against the selected window; no onward commitment is assumed.'
                : 'Travel, opening hours and your arrival deadline are checked together.'}
          </p>
        </div>
      </form>
      <section className="explore-results" aria-labelledby="explore-results-title" aria-live="polite">
        <h2 id="explore-results-title">Recommendations</h2>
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
                    result.openEnded.filter(c => c.outbound && c.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL').map(candidateCard)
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
                    result.feasible.map(candidateCard)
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
                    result.conditional.map(candidateCard)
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
                key={`${tripId}:${userId}:${opportunity?.id}:${requestVersion.current}`}
                tripId={tripId}
                context={searchInputs}
                candidates={[...result.feasible, ...result.conditional]}
                timeZone={opportunity?.timeZone}
                onAdded={data => {
                  setPlanAdded(
                    `Added ${data.itineraryItemIds.length} planned activities. Open Itinerary to view them. No reservation was created.`
                  );
                  clearSelectedWindow();
                  loadOpportunities(false, null, true);
                  onItineraryChanged?.();
                }}
              />
            )}
            {(result.discovery?.remaining > 0 || result.discovery?.widerSearchAvailable) && (
              <button type="button" disabled={busy || expired} onClick={event => explore(event, true)}>
                {result.discovery.remaining > 0
                  ? `Explore more places (${result.discovery.remaining} not yet assessed)`
                  : 'Search wider area'}
              </button>
            )}
          </>
        )}
        {hasRecommendations && !expired && !openEnded && (
          <details className="explore-card explore-details">
            <summary>Plan rest / next commitment</summary>
            <p className="explore-muted">
              Assess one selected plan at its displayed visit finish. Extra route checks run only when requested. No hotel or sleep duration
              is assumed.
            </p>
            <label className="explore-field">
              Exploration destination
              <select
                value={restCandidate}
                onChange={event => {
                  clearRestAssessment();
                  setRestCandidate(event.target.value);
                }}
              >
                <option value="">Choose a recommendation</option>
                {[...result.feasible, ...result.conditional].map(item => (
                  <option key={item.place.id} value={item.place.id} disabled={!item.visitEndsAt}>
                    {item.place.name}
                  </option>
                ))}
              </select>
            </label>
            <p className="explore-muted">
              {restLocation ? `Resting at ${restLocation.name}.` : 'No resting location selected; estimate remaining scheduling time.'}
            </p>
            <button
              type="button"
              onClick={() => {
                if (endpointDraft) cancelEndpointEdit();
                clearRestAssessment();
                originRequest.current?.abort();
                originRequest.current = null;
                originPurpose.current = 'REST';
                setOriginQuery('');
                setOriginChoices([]);
                setOriginStatus('');
                setOriginLoading(false);
                setChoosingRest(true);
              }}
            >
              Choose resting location
            </button>
            {restLocation && (
              <>
                {modeOverride('Travel to rest location', travelToRestMode, value => {
                  clearRestAssessment();
                  setTravelToRestMode(value);
                })}
                <button
                  type="button"
                  onClick={() => {
                    clearRestAssessment();
                    setRestLocation(null);
                    setTravelToRestMode('');
                  }}
                >
                  No resting location
                </button>
              </>
            )}
            {restCandidate &&
              opportunity?.after &&
              !windowCommitment(opportunity) &&
              modeOverride('Travel to next booking', onwardMode, value => {
                clearRestAssessment();
                setOnwardMode(value);
              })}
            {choosingRest && (
              <>
                <label className="explore-field">
                  Resting place name or address
                  <input
                    value={originQuery}
                    onChange={event => {
                      originRequest.current?.abort();
                      originRequest.current = null;
                      setOriginLoading(false);
                      setOriginQuery(event.target.value);
                      setOriginStatus('');
                    }}
                  />
                </label>
                <button type="button" disabled={originLoading || originQuery.trim().length < 2} onClick={findOrigins}>
                  Find resting place
                </button>
                {originLoading && <p role="status">Finding places…</p>}
                {originStatus && <p role="status">{originStatus}</p>}
                {originChoices.length > 0 && (
                  <label className="explore-field">
                    Resting place
                    <select
                      value=""
                      onChange={event => {
                        const place = originChoices.find(item => item.id === event.target.value);
                        if (place) {
                          clearRestAssessment();
                          setRestLocation(place);
                          setChoosingRest(false);
                          originRequest.current?.abort();
                          originRequest.current = null;
                          setOriginLoading(false);
                          setChangingOrigin(false);
                          setManualOrigin(false);
                        }
                      }}
                    >
                      <option value="">Choose a resting place</option>
                      {originChoices.map(place => (
                        <option key={place.id} value={place.id}>
                          {place.name} — {place.address}
                        </option>
                      ))}
                    </select>
                  </label>
                )}
                {originChoices.length > 0 && (
                  <>
                    <p translate="no">Google Maps</p>
                    {attribution(originChoices.flatMap(place => place.attributions || []))}
                  </>
                )}
              </>
            )}
            <button type="button" disabled={!restCandidate || restBusy || busy} onClick={assessRest}>
              {restBusy ? 'Checking travel…' : 'Assess selected plan'}
            </button>
            {restError && <p role="status">{restError}</p>}
            {restResult && (
              <div role="status">
                <strong>{restResult.status.replaceAll('_', ' ')}</strong>
                <p className="explore-muted">Times shown in {opportunity?.timeZone}.</p>
                {restResult.availableMinutes != null && (
                  <p>
                    {restResult.availableMinutes} minutes{' '}
                    {restResult.restingLocationSelected ? 'at the selected resting place' : 'of remaining scheduling time'}.
                  </p>
                )}
                {restResult.leaveRestBy && (
                  <p>
                    Leave for the next commitment by {time(restResult.leaveRestBy, opportunity?.timeZone)}; arrive by{' '}
                    {time(restResult.requiredArrivalAt, opportunity?.after?.timeZone || opportunity?.timeZone)}.
                  </p>
                )}
                {restResult.warnings.map(warning => (
                  <p key={warning}>{warning}</p>
                ))}
                {restResult.routes?.map((route, index) => (
                  <p key={index}>
                    {restResult.restingLocationSelected
                      ? index === 0
                        ? 'Attraction → rest location'
                        : 'Rest location → next booking'
                      : 'Attraction → next booking'}{' '}
                    · {modeLabels[route.mode] || 'Mode unverified'} ·{' '}
                    {Number.isFinite(Date.parse(route.arrivalAt) - Date.parse(route.departureAt)) &&
                    Date.parse(route.arrivalAt) >= Date.parse(route.departureAt)
                      ? `${Math.ceil((Date.parse(route.arrivalAt) - Date.parse(route.departureAt)) / 60000)} minutes · `
                      : ''}
                    {time(route.departureAt, opportunity?.timeZone)} →{' '}
                    {time(route.arrivalAt, opportunity?.after?.timeZone || opportunity?.timeZone)} {attribution(route.attributions || [])}
                  </p>
                ))}
              </div>
            )}
          </details>
        )}
        {hasRecommendations && !expired && !resolutionNeeded && (
          <details className="explore-card explore-details" open={compareIds.length > 0 || Boolean(comparison) || undefined}>
            <summary>Compare destinations & what-if plans</summary>
            {error && showComparisonError && (
              <p className="status-message error" role="alert">
                {error}
              </p>
            )}
            <p className="explore-muted">
              Select up to two destinations. Compare them under one refreshed baseline, then evaluate an alternative. Routes are estimates;
              unknown facts remain unknown.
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
                  <h4 id="explore-whatif-title">What would change?</h4>
                  <div className="explore-grid">
                    <label className="explore-field">
                      Alternative travel mode
                      <select value={scenarioMode} onChange={event => changeScenario(setScenarioMode, event.target.value)}>
                        {Object.entries(modeLabels).map(([value, label]) => (
                          <option key={value} value={value}>
                            {label}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label className="explore-field">
                      Leave later (minutes)
                      <input
                        type="number"
                        min="0"
                        max="1440"
                        disabled={Boolean(scenarioDeparture)}
                        value={delay}
                        onChange={event => changeScenario(setDelay, event.target.value)}
                      />
                    </label>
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
                  </div>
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
                          placeholder="e.g. Asia/Kolkata"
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
                  <p className="explore-muted">
                    Edits do not call providers. Evaluate explicitly to refresh both plans for their exact departure times. If the previous
                    departure is past, the baseline is clearly labelled as refreshed.
                  </p>
                  <button type="button" onClick={() => compare(true)} disabled={busy}>
                    {busy ? 'Evaluating…' : 'Evaluate what-if'}
                  </button>
                </section>
              </ExploreComparisons>
            )}
          </details>
        )}
        {result && (
          <>
            <details className="explore-details">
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
              {!['OPEN_ENDED', 'READY', 'NO_FUTURE_COMMITMENT'].includes(result.contextStatus) && (
                <p>
                  Search is blocked for {commitment?.title || 'the selected traveler'}. Resolve the issue shown in the commitment section,
                  then retry. Other search inputs and per-item timezone confirmations are retained.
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
            </details>
            <p className="explore-google" translate="no">
              Google Maps
            </p>
          </>
        )}
      </section>
    </section>
  );
}
