import { forwardRef, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { windowCommitment, effectiveModes, sameModes } from '../utils/journeyModes.js';
import { problemMessage } from '../utils/problemMessage.js';
import { suggestedVisitMinutes } from './ExploreActivityPlan';
import { restSentence } from '../utils/restSentence';
import { usePlaceNames } from '../hooks/usePlaceNames.js';
import { NEXT, stopTitle } from '../utils/stopNames.js';

/**
 * When the traveller stops exploring for the rest check: the start of the visit plus how long they say they will stay, never later
 * than the end the window allows. Without a usable stay (or a known visit start) it falls back to that latest end, which is what the
 * check used before the traveller could say how long they would stay.
 */
export function leaveAfterStay(candidate, stayMinutes) {
  const start = Date.parse(candidate?.visitStartsAt);
  const latest = Date.parse(candidate?.visitEndsAt);
  if (!Number.isFinite(start) || !Number.isFinite(latest) || !(stayMinutes > 0)) return candidate?.visitEndsAt;
  return new Date(Math.min(start + stayMinutes * 60000, latest)).toISOString();
}

// Owns the rest check. ExploreTab resets it through the handle when the window or the recommendations change; the place search
// it shares with the starting point comes in as `search`.
const RestPlanner = forwardRef(function RestPlanner(
  {
    tripId, visible, result, opportunity, searchInputs, planningContext, requestVersion, onwardMode, onOnwardMode, busy, search,
    modeOverride, attribution,
  },
  ref
) {
  const { names } = usePlaceNames();
  const {
    originRequest, originPurpose, setOriginQuery, setOriginChoices, setOriginStatus, setOriginLoading, originQuery, originLoading,
    findOrigins, originStatus, originChoices, setChangingOrigin, setManualOrigin, endpointDraft, cancelEndpointEdit,
  } = search;
  const [restCandidate, setRestCandidate] = useState('');
  const [restStay, setRestStay] = useState('');
  const [restLocation, setRestLocation] = useState(null);
  const [choosingRest, setChoosingRest] = useState(false);
  const [restResult, setRestResult] = useState(null);
  const [restBusy, setRestBusy] = useState(false);
  const [restError, setRestError] = useState('');
  const [travelToRestMode, setTravelToRestMode] = useState('');
  const restRequest = useRef(null);
  function clearRestAssessment() {
    restRequest.current?.abort();
    restRequest.current = null;
    setRestResult(null);
    setRestError('');
    setRestBusy(false);
  }
  function restStayMinutes(candidate) {
    if (restStay !== '') return Number(restStay);
    return suggestedVisitMinutes(candidate?.place, searchInputs?.minimumVisitMinutes ?? undefined);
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
          leaveAt: leaveAfterStay(candidate, restStayMinutes(candidate)),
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
  function restDetails() {
    const chosen = [...result.feasible, ...result.conditional].find(item => item.place.id === restCandidate);
    const next = windowCommitment(opportunity) || opportunity?.after;
    return {
      placeName: chosen?.place.name,
      visitMinutes: chosen ? restStayMinutes(chosen) : null,
      zone: next?.timeZone || opportunity?.timeZone,
    };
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
  useImperativeHandle(ref, () => ({
    invalidate() {
      clearRestAssessment();
      setRestCandidate('');
      setChoosingRest(false);
    },
    stopChoosing: () => setChoosingRest(false),
    clearPlace() {
      setRestLocation(null);
      setChoosingRest(false);
      setTravelToRestMode('');
    },
  }));
  useEffect(() => () => restRequest.current?.abort(), []);
  if (!visible) return null;
  return (
    <details className="explore-card explore-details">
      <summary>Rest before your next booking</summary>
      <p className="explore-muted">
        Checks if you can visit a place and still rest somewhere before your next booking.
      </p>
      <label className="explore-field">
        Place you'll visit
        <select
          value={restCandidate}
          onChange={event => {
            clearRestAssessment();
            setRestStay('');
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
      <label className="explore-field">
        How long will you stay? <span>minutes</span>
        <input
          type="number"
          min="1"
          max="1440"
          value={restStay === '' ? restDetails().visitMinutes ?? '' : restStay}
          onChange={event => {
            clearRestAssessment();
            setRestStay(event.target.value);
          }}
        />
      </label>
      <p className="explore-muted">
        {restLocation ? `Then rest at: ${restLocation.name}.`
          : "Then rest at: no place chosen yet (we'll just estimate the time you have left)."}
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
          onOnwardMode(value);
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
        {restBusy ? 'Checking travel…' : 'Check if I have time to rest'}
      </button>
      {restError && <p role="status">{restError}</p>}
      {restResult && (
        <p role="status">
          {restSentence(restResult, stopTitle(windowCommitment(opportunity) || opportunity?.after, names, NEXT), restLocation?.name,
            restDetails())}
        </p>
      )}
    </details>
  );
});

export default RestPlanner;
