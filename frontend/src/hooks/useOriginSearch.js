import { useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import {
  lookupVenueOrigins,
  readReservation,
  refreshOpportunities,
  saveEndingLocation,
  venueChoices,
  verifySavedEndpoint,
} from '../api/originApi.js';
import { bookingEndpointChoice, freshObservation } from '../utils/locationObservation.js';
import { problemMessage } from '../utils/problemMessage.js';
import { venueSearchText } from '../utils/meetingSearchText.js';
import { PREVIOUS, stopTitle } from '../utils/stopNames.js';
import { usePlaceNames } from './usePlaceNames.js';

function startingPointChoice(before, point) {
  return {
    id: 'current-starting-point',
    name: before.locationName || before.title,
    address: before.originRequiresConfirmation ? 'Confirm ending location' : 'Confirmed starting location',
    coordinates: point,
    attributions: [],
  };
}

function seedStatus(before, point, names) {
  if (point && before?.originRequiresConfirmation) {
    return 'Confirm that this venue is where the activity ends, or change the starting point.';
  }
  if (point && before) return `Using the location of ${stopTitle(before, names, PREVIOUS)}.`;
  if (before) return `Choose where you will start after ${stopTitle(before, names, PREVIOUS)}; its location is missing.`;
  return '';
}

/** `savedEndpointChoice` is a ref the hook keeps current; the screen reads `endpointChoice` but never sets it. */
export function useOriginSearch(trip, opportunity, startPoint, guards, on) {
  const { tripId, userId, workflow, busy, endingLocation, nextItemId, endEstimates, timeZoneClarifications, requestedStart } = trip;
  const { savedEndpointChoice } = trip;
  const { explicitOrigin, observation, latitude, longitude, originName } = startPoint;
  const { names } = usePlaceNames();
  const { selectedWindow, requestVersion, previewRequest, membersTrip } = guards;
  const [endpointChoice, setEndpointChoice] = useState(null);
  const [endpointChoiceStatus, setEndpointChoiceStatus] = useState('IDLE');
  const [savedUnknownAnswer, setSavedUnknownAnswer] = useState(null);
  const endpointPickerChoice = useRef(null);
  const endpointChoiceRequest = useRef(null);
  const [changingOrigin, setChangingOrigin] = useState(false);
  const [originSelection, setOriginSelection] = useState('');
  const [manualOrigin, setManualOrigin] = useState(false);
  const [originQuery, setOriginQuery] = useState('');
  const [originChoices, setOriginChoices] = useState([]);
  const [originStatus, setOriginStatus] = useState('');
  const [originLoading, setOriginLoading] = useState(false);
  const originRequest = useRef(null);
  const originLookupKind = useRef(null);
  const originPurpose = useRef('ORIGIN');
  const [endpointResolution, setEndpointResolution] = useState('IDLE');
  const [endpointDraft, setEndpointDraft] = useState(null);
  const [endpointSaving, setEndpointSaving] = useState(false);
  const [endpointFeedback, setEndpointFeedback] = useState(null);
  const openEnded = workflow === 'OPEN_ENDED';
  const endpointEvidence = opportunity?.before?.endingEvidence;

  // A booking answered "I do not know yet" keeps the word UNKNOWN; a booking never asked has nothing saved.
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

  function reset() {
    originRequest.current?.abort();
    originRequest.current = null;
    originLookupKind.current = null;
    originPurpose.current = 'ORIGIN';
    setOriginLoading(false);
    setOriginQuery('');
    setOriginChoices([]);
    setOriginSelection('');
    setOriginStatus('');
    setManualOrigin(false);
    setChangingOrigin(false);
  }

  function seed(window, point) {
    const before = window.before;
    originRequest.current?.abort();
    originRequest.current = null;
    originLookupKind.current = null;
    setChangingOrigin(false);
    setOriginQuery('');
    setManualOrigin(false);
    setOriginSelection(point ? 'current-starting-point' : '');
    setOriginChoices(point ? [startingPointChoice(before, point)] : []);
    setOriginStatus(seedStatus(before, point, names));
    setOriginLoading(false);
  }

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
    const bias = on.searchBias();
    const biasQuery = bias ? `&biasLatitude=${encodeURIComponent(bias.latitude)}&biasLongitude=${encodeURIComponent(bias.longitude)}` : '';
    const originItemId = opportunity?.before?.itineraryItemId;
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
      const choices = venueChoices(data);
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
    setOriginStatus(`Finding the venue of ${stopTitle(item.before, names, PREVIOUS)}…`);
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
        reservation = await readReservation(tripId, item.before.itineraryItemId, {
          signal: controller.signal,
          failure: 'Unable to read the preceding activity’s venue.',
        });
      }
      const location = sameMeeting
        ? cachedMeeting || reservation?.structuredLocation
        : reservation?.endingLocation || reservation?.structuredLocation;
      const query = venueSearchText(location);
      if (!query) {
        setOriginChoices([]);
        if (resolvingEndpoint) setEndpointResolution('FAILED');
        setOriginStatus('This booking has no location to search for. Search for its name or address.');
        return;
      }
      if (
        controller.signal.aborted ||
        originRequest.current !== controller ||
        selectedWindow.current !== item.id ||
        originPurpose.current !== lookupPurpose
      )
        return;
      const data = await lookupVenueOrigins(tripId, userId, item.before.itineraryItemId, query, controller.signal);
      if (
        controller.signal.aborted ||
        originRequest.current !== controller ||
        selectedWindow.current !== item.id ||
        originPurpose.current !== lookupPurpose
      )
        return;
      const choices = venueChoices(data);
      setOriginChoices(choices);
      if (resolvingEndpoint) setEndpointResolution(choices.length ? 'IDLE' : 'FAILED');
      setOriginStatus(
        choices.length && item.before.endingEvidence?.confirmed
          ? endpointPickerChoice.current === 'SAME_AS_MEETING_POINT'
            ? 'Select the matching meeting location.'
            : 'Select the matching place to verify the saved activity endpoint.'
          : choices.length
            ? `Confirm where ${stopTitle(item.before, names, PREVIOUS)} ends. Its meeting venue may differ from its ending point.`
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
      on.stopChoosingRest();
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
      !(workflow === 'OPEN_ENDED') &&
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
      const data = await verifySavedEndpoint(tripId, evidence, controller.signal);
      if (controller.signal.aborted || selectedWindow.current !== item.id || originRequest.current !== controller) return;
      const place = data.place;
      if (data.version !== evidence.version || !place?.coordinates) throw new Error('Refresh the window’s endpoint evidence.');
      setEndpointResolution('IDLE');
      on.setEndingName(place.name);
      on.setEndingLocation({
        coordinates: place.coordinates,
        source: 'SELECTED',
        observedAt: new Date().toISOString(),
        accuracyMeters: null,
      });
      if (defaultOrigin) {
        on.setStartPoint({
          latitude: String(place.coordinates.latitude),
          longitude: String(place.coordinates.longitude),
          observation: { source: 'SELECTED', observedAt: new Date().toISOString(), accuracyMeters: null },
          originName: place.name,
        });
      }
      setOriginStatus(
        savedEndpointChoice.current?.choice === 'SAME_AS_MEETING_POINT'
          ? 'Meeting place found on the map.'
          : 'Confirmed activity endpoint verified.'
      );
    } catch (failure) {
      if (!controller.signal.aborted && selectedWindow.current === item.id) {
        setEndpointResolution('FAILED');
        on.error(failure.message);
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
      on.error('Reload the saved ending-location choice before verifying it.');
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
    on.error('');
    setEndpointResolution('IDLE');
  }
  function changeEndpointChoice(choice) {
    if (endpointSaving) return;
    if (choice === 'LOCATION') {
      cancelEndpointEdit();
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
    on.invalidate();
    previewRequest.current?.abort();
    on.setWindowPreview(null);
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
            ? {
                name: place.name,
                address: place.address,
                latitude: place.coordinates.latitude,
                longitude: place.coordinates.longitude,
              }
            : null,
        placeId: place?.id || null,
        version: evidence.version,
      };
      const saved = await saveEndingLocation(tripId, evidence.reservationId, review, controller.signal);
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
      const fresh = await refreshOpportunities(
        tripId,
        { userId: Number(userId), expectedEnds: endEstimates, timeZoneClarifications, completedAt: {} },
        controller.signal
      );
      if (controller.signal.aborted || selectedWindow.current !== selected.id || requestVersion.current !== version) return;
      const window = fresh.opportunities.find(item => item.id === selected.id);
      if (!window) {
        on.windowGone();
        return;
      }
      const confirmed =
        place && saved.endingPlaceId === place.id
          ? { coordinates: place.coordinates, source: 'SELECTED', observedAt: place.observedAt, accuracyMeters: null }
          : null;
      on.endingSaved({ fresh, window, place, confirmed, previous: { origin: previousOrigin, requestedStart: previousStart } });
      if (freshObservation(confirmed)) setEndpointResolution('IDLE');
      setChangingOrigin(false);
      setManualOrigin(false);
      setOriginStatus('Activity ending location saved.');
      setEndpointFeedback({ error: false, message: 'Activity ending location saved.' });
    } catch (failure) {
      if (!controller.signal.aborted && selectedWindow.current === selected.id) {
        if (!endpointDraft) {
          setEndpointResolution('FAILED');
          on.setEndingLocation(null);
        }
        on.setWindowPreview(null);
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
          on.error(failure.message);
        }
      }); // Existing endpoint/readiness evidence remains authoritative if provenance cannot be loaded.
    return () => controller.abort();
  }, [tripId, opportunity?.id, endpointEvidence?.reservationId, endpointEvidence?.version, openEnded]);

  return {
    endpointDraft, endpointFeedback, endpointResolution, endpointSaving,
    setEndpointDraft, setEndpointFeedback, setEndpointResolution, setEndpointSaving,
    findOrigins, resolveStartingVenue, openStartingPlaces, resolveSavedEndpoint, openEndingPlaces, cancelEndpointEdit,
    changeEndpointChoice, saveEndingPlace,
    changingOrigin, setChangingOrigin, originSelection, setOriginSelection, manualOrigin, setManualOrigin,
    originQuery, setOriginQuery, originChoices, setOriginChoices, originStatus, setOriginStatus,
    originLoading, setOriginLoading, originRequest, originLookupKind, originPurpose, reset, seed,
    endpointChoice,
    setEndpointChoice,
    endpointChoiceStatus,
    savedUnknownAnswer,
    endpointPickerChoice,
  };
}
