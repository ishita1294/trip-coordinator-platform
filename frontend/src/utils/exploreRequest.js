import { openEndedDeparture } from './openEndedStart.js';

function commitmentOverride({ commitment, destinationLat, destinationLng, zone, lead, placeId }, openEnded) {
  const supplied = destinationLat !== '' || lead !== '' || placeId !== '' || zone !== '';
  if (openEnded || !commitment || !supplied) return null;
  return {
    itineraryItemId: commitment.itineraryItemId,
    destination: destinationLat === '' ? null : { latitude: Number(destinationLat), longitude: Number(destinationLng) },
    timeZone: zone || null,
    arrivalLeadMinutes: lead === '' ? null : Number(lead),
    placeId: placeId || null,
  };
}

function selectedOpportunity({ opportunity, schedule, endEstimates }) {
  return { id: opportunity.id, revision: schedule.revision, expectedEnds: endEstimates, completedAt: {} };
}

function departureAt({ openEnded, opportunity, selectedDay, schedule }) {
  if (openEnded) return openEndedDeparture({ tripDay: selectedDay, hours: schedule?.hours });
  if (!opportunity) return null;
  return new Date(Math.max(Date.now(), new Date(opportunity.earliestStart).getTime())).toISOString();
}

function startContext({ openEnded, opportunity, endingLocation, requestedStartInstant }) {
  const evidence = opportunity?.before?.endingEvidence;
  return {
    precedingItemId: !openEnded ? opportunity?.before?.itineraryItemId || null : null,
    endpointReference:
      !openEnded && evidence ? { reservationId: evidence.reservationId, placeId: evidence.placeId, version: evidence.version } : null,
    endingLocation: !openEnded ? endingLocation : null,
    delayMinutes: 0,
    requestedAt: requestedStartInstant,
  };
}

/**
 * The body of an explore request. When `priorInputs` is given (Explore more), the earlier search's choices are kept so every page of
 * results answers the same question; only the start point is read again through `originForSearch`.
 */
export function buildExploreRequest({ trip, settings, arrival, originForSearch, prior, priorInputs }) {
  const { openEnded, opportunity } = trip;
  const inputs = {
    userId: Number(trip.userId),
    ...originForSearch(),
    startContext: startContext(trip),
    workflow: openEnded ? 'OPEN_ENDED' : trip.workflow,
    continuation: prior?.discovery?.continuation || null,
    evaluatedPlaceIds: prior?.discovery?.evaluatedPlaceIds || [],
    mode: settings.mode,
    ...settings.journeyOverrides,
    preference: settings.preference,
    intent: settings.intent || null,
    minimumVisitMinutes: settings.minimum === '' ? null : Number(settings.minimum),
    scheduleTimeZone: null,
    commitmentOverride: commitmentOverride(arrival, openEnded),
    opportunity: !openEnded && opportunity ? selectedOpportunity(trip) : null,
    departureAt: departureAt(trip),
    timeZoneClarifications: Object.entries(trip.timeZoneClarifications).map(([id, timeZone]) => ({ itineraryItemId: Number(id), timeZone })),
  };
  return priorInputs ? keepEarlierChoices(inputs, priorInputs, originForSearch) : inputs;
}

function keepEarlierChoices(inputs, priorInputs, originForSearch) {
  delete inputs.location;
  delete inputs.originPlaceId;
  Object.assign(inputs, originForSearch(priorInputs));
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
  return inputs;
}
