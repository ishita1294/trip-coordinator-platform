import { useEffect, useMemo, useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi';
import { readResponse, acceptLifecycleReview } from '../api/travelDocumentsApi';
import { formatDayTime, friendlyDateText } from '../utils/dateFormat.js';
import { debugOn } from '../utils/debugMode.js';
import { answerForStatus, statusForAnswer } from '../utils/travelDocumentUtils.js';
import { filterZoneChoices, isValidZone, zoneChoices, zoneLabel } from '../utils/timeZones.js';

const fields = [
  ['name', 'Activity name', 'text'],
  ['provider', 'Provider', 'text'],
  ['bookingReference', 'Booking reference', 'text'],
  ['startDate', 'Start date', 'date'],
  ['startTime', 'Start time', 'time'],
  ['endDate', 'End date', 'date'],
  ['endTime', 'End time', 'time'],
  ['durationMinutes', 'Length (minutes)', 'number'],
  ['timezone', 'Time zone', 'timezone'],
  ['requiredArrivalLocal', 'Required arrival', 'datetime-local'],
  ['arrivalLeadMinutes', 'How early to arrive (minutes)', 'number'],
];
const materialFields = [...fields.map(([key]) => key), 'meetingPoint', 'endingPoint', 'endingLocationChoice', 'lifecycle'];
const clock = value => (value == null || value === '' ? null : value.replace(/(:\d\d):00$/, '$1'));
function originalFacts(booking, arrival, lifecycle) {
  return {
    ...booking,
    ...(lifecycle ? { lifecycle } : {}),
    requiredArrivalLocal: clock(arrival?.requiredArrivalLocal),
    endingLocationChoice: booking.initialEndingLocationChoice ?? (booking.endingPoint ? 'LOCATION' : 'UNKNOWN'),
  };
}
function comparable(key, value) {
  if (key === 'requiredArrivalLocal') return clock(value);
  if ((key === 'startTime' || key === 'endTime') && value?.length === 5) return `${value}:00`;
  return value ?? null;
}
function correctionChanges(originals, drafts, baseline = originals) {
  return originals.flatMap((original, bookingIndex) =>
    materialFields.flatMap(field => {
      const before = comparable(field, baseline[bookingIndex][field]),
        after = comparable(field, drafts[bookingIndex][field]);
      return JSON.stringify(before) === JSON.stringify(after)
        ? []
        : [{ bookingIndex, field, originalValue: original[field] ?? null, proposedValue: after }];
    })
  );
}
const assessmentLabels = {
  SOURCE_SUPPORTED_BY_AI_REVIEW: 'Supported by AI source review',
  SOURCE_CONTRADICTED: 'Contradicted by source assessment',
  UNRESOLVED: 'Unresolved',
  USER_REPORTED_LIFECYCLE_CLARIFICATION: 'User-reported lifecycle clarification — not document-verified',
};
function CorrectionAssessment({ review }) {
  let assessment;
  try {
    assessment = JSON.parse(review.assessmentJson);
  } catch {
    return <p role="alert">The source assessment could not be read. Reload review.</p>;
  }
  return (
    <div aria-label="Source assessment">
      <p>Lifecycle clarifications are user reports. Check source assessments against the original document.</p>
      {assessment.model && (
        <p>{assessment.model === 'USER_DECLARATION' ? 'Review basis: user declaration' : `AI reviewer: ${assessment.model}`}</p>
      )}
      {assessment.findings?.map((finding, index) => (
        <div key={index}>
          <strong>
            Booking {finding.bookingIndex + 1} · {finding.field}: {assessmentLabels[finding.outcome] || 'Unresolved'}
          </strong>
          {finding.sourceExcerpt && <p>AI-reported source excerpt: {finding.sourceExcerpt}</p>}
          {finding.bookingAssociation && <p>AI-reported booking association: {finding.bookingAssociation}</p>}
          {finding.uncertainty && <p>Uncertainty: {finding.uncertainty}</p>}
        </div>
      ))}
    </div>
  );
}
const correctionFieldLabels = {
  lifecycle: 'Booking status',
  name: 'Booking name',
  provider: 'Provider',
  bookingReference: 'Booking reference',
  startDate: 'Start date',
  startTime: 'Start time',
  endDate: 'End date',
  endTime: 'End time',
  timezone: 'Time zone',
  requiredArrivalLocal: 'Required arrival',
  meetingPoint: 'Meeting point',
  endingPoint: 'Ending location',
  instructions: 'Instructions',
};
function correctionValue(value) {
  if (value == null || value === '') return 'Not established';
  if (typeof value !== 'object') return friendlyDateText(String(value));
  if (value.state) return [value.state, value.reason].filter(Boolean).join(' — ');
  if (value.status) return [value.value || 'Unresolved', ...(value.alternatives || [])].map(correctionValue).join(' / ');
  return (
    [value.name, value.address, value.entrance, value.instructions, value.date, value.time]
      .filter(Boolean)
      .join(' · ') || 'Not established'
  );
}
export function CorrectionHistory({ reviews }) {
  if (!reviews.length) return null;
  return (
    <details className="document-review-notes">
      <summary>Correction history</summary>
      {reviews.map(review => {
        let changes;
        try {
          changes = JSON.parse(review.changesJson);
          if (!Array.isArray(changes)) throw new Error();
        } catch {
          return (
            <p key={review.id} role="status">
              Correction history could not be read.
            </p>
          );
        }
        return (
          <section key={review.id} aria-label="Accepted correction provenance">
            <h4>Accepted {formatDayTime(review.acceptedAt)}</h4>
            <ul>
              {changes.map((change, index) => (
                <li key={index}>
                  Booking {change.bookingIndex + 1} · {correctionFieldLabels[change.field] || change.field}:{' '}
                  {correctionValue(change.originalValue)} → {correctionValue(change.proposedValue)}
                  {change.field === 'lifecycle' ? ' (user clarification)' : ''}
                </li>
              ))}
            </ul>
            {review.assessmentJson && (
              <details>
                <summary>Correction source assessment</summary>
                <CorrectionAssessment review={review} />
              </details>
            )}
          </section>
        );
      })}
    </details>
  );
}
/** How many matching zones are listed at once, so the list stays short and quick to scan. */
const MOST_SHOWN = 40;

export function TimeZonePicker({ value, onChange, label = 'Time zone', disabled = false }) {
  const [query, setQuery] = useState('');
  const all = useMemo(() => zoneChoices(), []);
  const matches = useMemo(() => filterZoneChoices(all, query).slice(0, MOST_SHOWN), [all, query]);
  const chosen = value && !matches.some(choice => choice.value === value)
    ? [all.find(choice => choice.value === value) || (isValidZone(value) ? { value, label: `${zoneLabel(value)} · ${value}` } : null)]
    : [];
  const options = [...chosen.filter(Boolean), ...matches];
  return (
    <div className="timezone-picker">
      <label>{label}
        <select aria-label={label} value={value || ''} disabled={disabled} onChange={event => onChange(event.target.value)}>
          <option value="">Choose a city…</option>
          {options.map(choice => <option key={choice.value} value={choice.value}>{choice.label}</option>)}
        </select>
      </label>
      <label>Search by city
        <input type="search" value={query} disabled={disabled} autoComplete="off" placeholder="Search by city name"
               onChange={event => setQuery(event.target.value)} />
      </label>
    </div>
  );
}

export default function TourCorrectionReview({
  baseUrl,
  documentId,
  extractionId,
  bookings,
  arrivals,
  onChange,
  disabled,
  resetAcceptance,
  requireEffectivePreview = false,
  eligibleBookingIndexes = null,
  lifecycleFacts = null,
  partialConfirmation = false,
  acceptedStateToken = null,
  effectiveBookings = null,
  mutableBookingIndexes = null,
  onLifecycleAccepted,
  onStaleReview,
}) {
  const originals = useMemo(
    () =>
      bookings.map((b, i) =>
        originalFacts(
          b,
          arrivals.find(a => a.bookingIndex === i),
          lifecycleFacts?.[i]
        )
      ),
    [bookings, arrivals, lifecycleFacts]
  );
  const initialDrafts = useMemo(
    () =>
      originals.map((original, i) => ({
        ...original,
        ...(effectiveBookings?.[i] || {}),
        requiredArrivalLocal: effectiveBookings?.[i]?.requiredArrivalLocal ?? original.requiredArrivalLocal,
      })),
    [originals, effectiveBookings]
  );
  const [drafts, setDrafts] = useState(() => structuredClone(initialDrafts));
  const [editing, setEditing] = useState(false),
    [review, setReview] = useState(null),
    [accepted, setAccepted] = useState(false);
  const [busy, setBusy] = useState(false),
    [error, setError] = useState(''),
    [lifecycleSaved, setLifecycleSaved] = useState(false);
  const request = useRef(null),
    generation = useRef(0),
    inFlight = useRef(false);
  const changes = useMemo(() => correctionChanges(originals, drafts, initialDrafts), [originals, drafts, initialDrafts]);
  const lifecycleOnly = partialConfirmation && changes.length > 0 && changes.every(c => c.field === 'lifecycle');
  const lifecycleChanges = changes.some(c => c.field === 'lifecycle');
  const lifecycleInputError = changes
    .filter(c => c.field === 'lifecycle')
    .map(c => {
      if (!c.proposedValue.reason?.trim()) return `Explain the user-reported lifecycle for Booking ${c.bookingIndex + 1}.`;
      if (
        (c.originalValue.status === 'CONFLICTING' ||
          (c.originalValue.status === 'CLEAR' && c.originalValue.value !== c.proposedValue.state)) &&
        !c.proposedValue.acknowledgeSourceConflict
      )
        return `Acknowledge conflicting source information for Booking ${c.bookingIndex + 1}.`;
      return '';
    })
    .find(Boolean);
  const supported = useMemo(() => {
    if (!review || !Number.isInteger(review.id) || !Number.isInteger(review.version)) return false;
    try {
      const findings = JSON.parse(review.assessmentJson).findings;
      if (
        requireEffectivePreview &&
        (review.effectivePreview?.schemaVersion !== 3 ||
          !['tour-semantic-3.4'].includes(review.effectivePreview.contractIdentity) ||
          review.effectivePreview.extractionId !== extractionId ||
          review.effectivePreview.bookings?.length !== originals.length ||
          review.effectivePreview.bookings.some(
            (b, i) =>
              b.bookingIndex !== i ||
              !b.booking ||
              (!partialConfirmation &&
                !lifecycleChanges &&
                eligibleBookingIndexes != null &&
                b.confirmationEligible !== eligibleBookingIndexes.includes(i)) ||
              (!partialConfirmation &&
                lifecycleChanges &&
                (b.eligibility?.bookingIndex !== i || b.confirmationEligible !== (b.eligibility.disposition === 'ACTIVE_ELIGIBLE')))
          ))
      )
        return false;
      if (
        partialConfirmation &&
        (!['tour-semantic-3.4'].includes(review.effectivePreview?.contractIdentity) ||
          JSON.parse(review.assessmentJson).acceptedStateToken !== acceptedStateToken ||
          review.effectivePreview.bookings.some(
            b =>
              typeof b.confirmationEligible !== 'boolean' ||
              b.eligibility?.bookingIndex !== b.bookingIndex ||
              (b.confirmationEligible && b.eligibility.disposition !== 'ACTIVE_ELIGIBLE')
          ))
      )
        return false;
      return (
        review.extractionId === extractionId &&
        !review.acceptedAt &&
        Array.isArray(findings) &&
        findings.length === changes.length &&
        changes.length > 0 &&
        changes.every(
          c =>
            findings.filter(
              f =>
                f.bookingIndex === c.bookingIndex &&
                f.field === c.field &&
                f.outcome === (c.field === 'lifecycle' ? 'USER_REPORTED_LIFECYCLE_CLARIFICATION' : 'SOURCE_SUPPORTED_BY_AI_REVIEW')
            ).length === 1
        )
      );
    } catch {
      return false;
    }
  }, [
    review,
    changes,
    extractionId,
    requireEffectivePreview,
    originals.length,
    eligibleBookingIndexes,
    lifecycleChanges,
    partialConfirmation,
    acceptedStateToken,
  ]);
  useEffect(
    () => () => {
      generation.current++;
    },
    []
  );
  useEffect(() => {
    generation.current++;
    setAccepted(false);
    setReview(null);
    request.current = null;
  }, [resetAcceptance]);
  useEffect(() => {
    onChange({
      ready: !editing || (supported && accepted && !lifecycleOnly),
      lifecyclePreview: editing && supported && accepted && !lifecycleOnly ? review.effectivePreview : null,
      correctionAcceptance: editing && supported && accepted && !lifecycleOnly ? { reviewId: review.id, version: review.version } : null,
      unknownEndpointIndices:
        editing && supported && accepted
          ? changes
              .filter(
                c =>
                  (c.field === 'endingLocationChoice' && c.proposedValue === 'UNKNOWN') ||
                  (c.field === 'endingPoint' && c.proposedValue === null)
              )
              .map(c => c.bookingIndex)
          : [],
      endpointIndices: editing
        ? changes.filter(c => ['endingPoint', 'endingLocationChoice'].includes(c.field)).map(c => c.bookingIndex)
        : [],
      effective:
        editing && supported && accepted && !lifecycleOnly
          ? requireEffectivePreview
            ? review.effectivePreview.bookings.map(b => ({
                ...b.booking,
                requiredArrivalLocal: b.requiredArrivalLocal,
                initialEndingLocationChoice: b.endingLocationChoice,
              }))
            : drafts
          : null,
    });
  }, [editing, supported, accepted, review, drafts, changes, onChange, requireEffectivePreview, lifecycleOnly]);
  function edit(index, field, value) {
    generation.current++;
    request.current = null;
    setReview(null);
    setAccepted(false);
    setLifecycleSaved(false);
    setError('');
    setDrafts(current => current.map((b, i) => (i === index ? { ...b, [field]: value } : b)));
  }
  function lifecycleEdit(index, patch) {
    const source = originals[index].lifecycle;
    const current = drafts[index].lifecycle;
    edit(index, 'lifecycle', {
      state: current?.state || (source?.status === 'CLEAR' ? source.value : 'UNKNOWN'),
      reason: current?.reason || '',
      acknowledgeSourceConflict: current?.acknowledgeSourceConflict === true,
      ...patch,
    });
  }
  function location(index, key, field, value) {
    const previous = drafts[index][key] || {};
    // Changing documentary text never carries old geographic observations into the proposed location.
    const next = { name: previous.name || null, address: previous.address || null, [field]: value || null };
    const original = originals[index][key];
    const restored = original && (original.name || null) === next.name && (original.address || null) === next.address;
    edit(index, key, restored ? original : next);
  }
  function cancel() {
    generation.current++;
    setEditing(false);
    setDrafts(structuredClone(initialDrafts));
    setReview(null);
    setAccepted(false);
    setError('');
    request.current = null;
  }
  async function assess() {
    if (inFlight.current || disabled || changes.length === 0 || lifecycleInputError) return;
    const snapshot = JSON.stringify({ extractionId, changes });
    if (request.current?.snapshot !== snapshot) request.current = { snapshot, requestId: crypto.randomUUID() };
    const version = generation.current;
    inFlight.current = true;
    setBusy(true);
    setError('');
    try {
      const result = await readResponse(
        await apiFetch(`${baseUrl}/${documentId}/correction-reviews`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ extractionId, requestId: request.current.requestId, changes }),
        }),
        'Unable to review corrections. Retry the same request if the connection failed.'
      );
      if (generation.current === version) {
        if (result?.documentId !== documentId || result?.extractionId !== extractionId)
          throw new Error('The assessment belongs to another document or extraction. Reload review.');
        if (partialConfirmation && JSON.parse(result.assessmentJson).acceptedStateToken !== acceptedStateToken) {
          const stale = new Error('Booking information changed. Refresh and review again.');
          stale.status = 409;
          throw stale;
        }
        setReview(result);
        setAccepted(false);
      }
    } catch (failure) {
      if (generation.current === version) {
        if (partialConfirmation && failure.status === 409) await onStaleReview?.();
        if (generation.current === version) setError(failure.message);
      }
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }
  async function saveLifecycle() {
    if (inFlight.current || disabled || !supported || !accepted || !lifecycleOnly || lifecycleSaved) return;
    const version = generation.current;
    inFlight.current = true;
    setBusy(true);
    setError('');
    try {
      const result = await acceptLifecycleReview(baseUrl, documentId, review.id, extractionId, review.version);
      if (generation.current !== version) return;
      setLifecycleSaved(true);
      await onLifecycleAccepted(result);
      if (generation.current === version) {
        setEditing(false);
        setReview(null);
        setAccepted(false);
      }
    } catch (failure) {
      if (generation.current === version) {
        if (failure.status === 409) await onStaleReview?.();
        if (generation.current === version) setError(failure.message);
      }
    } finally {
      inFlight.current = false;
      if (generation.current === version) setBusy(false);
    }
  }
  return (
    <section className="document-corrections" aria-label="Booking corrections">
      {!editing ? (
        <button type="button" disabled={disabled} onClick={() => setEditing(true)}>
          Correct details
        </button>
      ) : (
        <>
          <h3>Correct booking details</h3>
          <p>Use the original document to check your changes.</p>
          {drafts.map((booking, index) =>
            mutableBookingIndexes != null && !mutableBookingIndexes.includes(index) ? null : eligibleBookingIndexes != null &&
              !eligibleBookingIndexes.includes(index) &&
              !lifecycleFacts ? null : (
              <fieldset key={index} disabled={disabled || busy}>
                <legend>Booking {index + 1}</legend>
                {lifecycleFacts && (
                  <details
                    className="document-lifecycle-correction"
                    aria-label={`Lifecycle clarification · Booking ${index + 1}`}
                    defaultOpen={originals[index].lifecycle?.status !== 'CLEAR'}
                  >
                    <summary>Is this booking still on?</summary>
                    <p>
                      {originals[index].lifecycle?.status === 'CLEAR'
                        ? 'The document gave a clear answer.'
                        : 'The document was not clear about this.'}
                      {debugOn() && ` (${originals[index].lifecycle?.status || 'MISSING'})`}
                      {' '}Your answer does not change the original reading.
                    </p>
                    <fieldset className="document-still-on">
                      <legend>Is this booking still on?</legend>
                      {[[true, 'Yes'], [false, 'No (cancelled)']].map(([answer, label]) => (
                        <label key={label}>
                          <input
                            type="radio"
                            name={`still-on-${index}`}
                            aria-label={`${label} · Booking ${index + 1}`}
                            checked={answerForStatus(booking.lifecycle?.state ||
                              (originals[index].lifecycle?.status === 'CLEAR' ? originals[index].lifecycle.value : 'UNKNOWN')) === answer}
                            onChange={() => lifecycleEdit(index, { state: statusForAnswer(answer) })}
                          />
                          {label}
                        </label>
                      ))}
                    </fieldset>
                    {debugOn() && (
                      <label>
                        Booking status
                        <select
                          aria-label={`User-reported lifecycle · Booking ${index + 1}`}
                          value={
                            booking.lifecycle?.state ||
                            (originals[index].lifecycle?.status === 'CLEAR' ? originals[index].lifecycle.value : 'UNKNOWN')
                          }
                          onChange={e => lifecycleEdit(index, { state: e.target.value })}
                        >
                          {['ACTIVE', 'CANCELLED', 'SUPERSEDED', 'PROVISIONAL', 'UNKNOWN'].map(value => (
                            <option key={value} value={value}>
                              {value}
                            </option>
                          ))}
                        </select>
                      </label>
                    )}
                    <label>
                      Explanation
                      <textarea
                        aria-label={`Lifecycle explanation · Booking ${index + 1}`}
                        maxLength={500}
                        value={booking.lifecycle?.reason || ''}
                        onChange={e => lifecycleEdit(index, { reason: e.target.value })}
                      />
                    </label>
                    <label className="document-correction-check">
                      <input
                        type="checkbox"
                        aria-label={`Acknowledge lifecycle source conflict · Booking ${index + 1}`}
                        checked={booking.lifecycle?.acknowledgeSourceConflict === true}
                        onChange={e => lifecycleEdit(index, { acknowledgeSourceConflict: e.target.checked })}
                      />
                      I acknowledge any conflicting document status. This is my report, not document verification.
                    </label>
                    <button type="button" onClick={() => edit(index, 'lifecycle', originals[index].lifecycle)}>
                      Retain original lifecycle · Booking {index + 1}
                    </button>
                  </details>
                )}
                <div className="document-form-grid document-correction-grid">
                  {fields.map(([field, label, type]) =>
                    type === 'timezone' ? (
                      <TimeZonePicker
                        key={field}
                        label={`${label} · Booking ${index + 1}`}
                        value={booking[field] ?? ''}
                        onChange={zone => edit(index, field, zone === '' ? null : zone)}
                      />
                    ) : (
                      <label key={field}>
                        {label}
                        <input
                          aria-label={`${label} · Booking ${index + 1}`}
                          type={type}
                          value={booking[field] ?? ''}
                          onChange={e =>
                            edit(index, field, e.target.value === '' ? null : type === 'number' ? Number(e.target.value) : e.target.value)
                          }
                        />
                      </label>
                    )
                  )}
                  {['name', 'address'].map(field => (
                    <label key={field}>
                      Meeting {field}
                      <input
                        aria-label={`Meeting ${field} · Booking ${index + 1}`}
                        value={booking.meetingPoint?.[field] || ''}
                        onChange={e => location(index, 'meetingPoint', field, e.target.value)}
                      />
                    </label>
                  ))}
                  <label>
                    Activity ending location
                    <select
                      aria-label={`Activity ending location · Booking ${index + 1}`}
                      value={booking.endingLocationChoice}
                      onChange={e => edit(index, 'endingLocationChoice', e.target.value)}
                    >
                      <option value="UNKNOWN">Unknown / not confirmed</option>
                      <option value="SAME_AS_MEETING_POINT">Same as booking meeting point</option>
                      <option value="LOCATION">Different location</option>
                    </select>
                  </label>
                  {booking.endingLocationChoice === 'LOCATION' &&
                    ['name', 'address'].map(field => (
                      <label key={field}>
                        Ending place {field}
                        <input
                          aria-label={`Ending place ${field} · Booking ${index + 1}`}
                          value={booking.endingPoint?.[field] || ''}
                          onChange={e => location(index, 'endingPoint', field, e.target.value)}
                        />
                      </label>
                    ))}
                </div>
                {!originals[index].endingPoint && (
                  <p>Ending location was not established in the document. Leave it unknown unless you can correct it from the source.</p>
                )}
              </fieldset>
            )
          )}
          {changes.length > 0 && (
            <details aria-label="Proposed changes">
              <summary>
                {changes.length} pending change{changes.length === 1 ? '' : 's'} — view details
              </summary>
              {changes.map(c => (
                <p key={`${c.bookingIndex}-${c.field}`}>
                  Booking {c.bookingIndex + 1} · {correctionFieldLabels[c.field] || c.field}:{' '}
                  <del>{correctionValue(c.originalValue)}</del>{' '}
                  → <ins>{correctionValue(c.proposedValue)}</ins>
                </p>
              ))}
            </details>
          )}
          <button type="button" disabled={disabled || busy || changes.length === 0 || !!lifecycleInputError} onClick={assess}>
            {busy
              ? 'Reviewing…'
              : lifecycleChanges
                ? changes.every(c => c.field === 'lifecycle')
                  ? 'Review lifecycle clarifications'
                  : 'Review clarifications and source corrections'
                : 'Review corrections against original document'}
          </button>
          <button type="button" disabled={disabled} onClick={cancel}>
            Cancel corrections
          </button>
          {lifecycleInputError && <p role="alert">{lifecycleInputError}</p>}
          {error && <p role="alert">{error}</p>}
          {review && <CorrectionAssessment review={review} />}
          {requireEffectivePreview && review && !review.effectivePreview && (
            <p role="alert">Application-validated booking preview is unavailable. Reload source review before accepting.</p>
          )}
          {requireEffectivePreview && review?.effectivePreview && (
            <section aria-label="Application-validated booking preview">
              <h4>Effective booking values before acceptance</h4>
              <p>
                Source support remains an AI assessment. User-reported lifecycle is separate from AI evidence and is not independently
                verified.
              </p>
              {review.effectivePreview.schedulingValidated === false && (
                <p role="status">
                  Scheduling is not validated.{' '}
                  {partialConfirmation
                    ? 'Some bookings still require scheduling review; only eligible bookings may be selected.'
                    : `Confirmation remains blocked: ${review.effectivePreview.confirmationBlockCode}. The document remains in review.`}
                </p>
              )}
              {review.effectivePreview.bookings
                .filter(b => b.lifecycleClarification)
                .map(b => (
                  <p key={`life-${b.bookingIndex}`}>
                    Booking {b.bookingIndex + 1}: proposed user-reported lifecycle {b.lifecycleClarification.state} ·{' '}
                    {b.lifecycleClarification.reason}.{' '}
                    {lifecycleOnly
                      ? 'Final acceptance is pending Save lifecycle clarifications.'
                      : 'Final acceptance is pending explicit selected confirmation.'}
                  </p>
                ))}
              {review.effectivePreview.schedulingValidated !== false &&
                review.effectivePreview.bookings.map(b =>
                  b.confirmationEligible === false ? (
                    <p key={b.bookingIndex}>
                      Booking {b.bookingIndex + 1}:{' '}
                      {b.eligibility?.disposition === 'HISTORICAL'
                        ? 'historical source only; excluded from confirmation'
                        : 'not eligible for confirmation in this preview; review its current state'}
                      .
                    </p>
                  ) : (
                    <div key={b.bookingIndex}>
                      <strong>Booking {b.bookingIndex + 1}</strong>
                      <p>
                        {b.booking.name} · {friendlyDateText(b.booking.startDate)} {friendlyDateText(b.booking.startTime)} →{' '}
                        {friendlyDateText(b.booking.endDate) || 'Unknown'} {friendlyDateText(b.booking.endTime)
                          || ''} · {b.booking.timezone}
                      </p>
                      <p>
                        Required arrival: {friendlyDateText(b.requiredArrivalLocal) || 'Not established'} · Meeting:{' '}
                        {b.booking.meetingPoint?.name || 'Not established'} · Ending: {b.endingLocationChoice}{' '}
                        {b.booking.endingPoint?.name || ''}
                      </p>
                      {b.invalidatedFields.length > 0 && (
                        <p>
                          Invalidated dependent values: {b.invalidatedFields.join(', ')}. Remaining values were revalidated or calculated
                          from structured inputs.
                        </p>
                      )}
                    </div>
                  )
                )}
            </section>
          )}
          {supported && (
            <label>
              <input type="checkbox" checked={accepted} disabled={disabled || busy} onChange={e => setAccepted(e.target.checked)} />
              {lifecycleOnly
                ? 'I explicitly accept these user-reported lifecycle clarifications without creating reservations'
                : lifecycleChanges
                  ? 'I accept these user-reported lifecycle clarifications and any source-supported corrections for confirmation'
                  : 'I accept this complete source-supported correction batch'}
            </label>
          )}
          {lifecycleOnly && supported && (
            <button type="button" disabled={disabled || busy || !accepted || lifecycleSaved} onClick={saveLifecycle}>
              {busy ? 'Saving lifecycle clarifications…' : 'Save lifecycle clarifications'}
            </button>
          )}
          {review && !supported && (
            <p role="status">
              These corrections cannot be confirmed. Revise the proposal or cancel corrections to retain the original extraction.
            </p>
          )}
        </>
      )}
    </section>
  );
}
