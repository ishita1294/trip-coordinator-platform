import TripDatesExtension, { TRIP_DATES_CODE } from './TripDatesExtension.jsx';
import TourBookingDetails from './TourBookingDetails';
import TourCorrectionReview, { CorrectionHistory } from './TourCorrectionReview';
import { debugOn } from '../utils/debugMode.js';
import { apiFetch } from '../api/authenticatedApi.js';
import { useCallback, useEffect, useRef, useState, useMemo } from 'react';

import { readResponse, uploadDocument, getBookingState } from '../api/travelDocumentsApi';
import { formatDayTime, friendlyDateText } from '../utils/dateFormat.js';
import { validateBookingState, canSelectBooking, bookingStatusLabels, schedulingBlockMessage } from '../utils/tourBookingState';
import {
  segmentFields,
  formatTimestamp,
  formatInBookingZone,
  endingConfirmationText,
  readingBanner,
  isComplete,
  isHistorical,
  displayValue,
  isAttractionTour,
  isCompleteAttractionTour,
} from '../utils/travelDocumentUtils';

export function EndpointClarification({ index,meeting,value,onChange,disabled,hasChoices=false }) {
  const start=()=>onChange({choice:'UNKNOWN',location:null,accepted:false});
  if(!value)return <button type="button" disabled={disabled} onClick={start}>
    {hasChoices?'Choose where it ends':'Say where it ends'} · Booking {index+1}</button>;
  const update=patch=>onChange({...value,...patch,accepted:false});
  return <fieldset disabled={disabled}>
    <legend>Where it ends · Booking {index+1}</legend>
    <p>The document does not say where this activity ends. Tell us if you know. This is your own answer;
    it is not checked against the document and does not change it.</p>
    <label>Where does it end?<select aria-label={`Where does it end · Booking ${index+1}`} value={value.choice}
      onChange={e=>update({choice:e.target.value,location:null})}>
      <option value="UNKNOWN">I do not know</option>
      <option value="SAME_AS_MEETING_POINT" disabled={!meeting?.name && !meeting?.address}>
        {meeting?.name ? `Same as ${meeting.name}` : 'Same as the meeting point'}</option>
        <option value="LOCATION">Somewhere else</option>
    </select></label>
    {value.choice==='SAME_AS_MEETING_POINT' && <p>{[meeting?.name,meeting?.address].filter(Boolean).join(' — ')}</p>}
    {value.choice==='LOCATION'
      && ['name','address'].map(field=>
      <label key={field}>Reported ending {field}<input aria-label={`Reported ending ${field} · Booking ${index+1}`}
      value={value.location?.[field] || ''} onChange={e=>update({location:{...value.location,[field]:e.target.value}})}/></label>)}
    <label><input type="checkbox" aria-label={`Accept user report · Booking ${index+1}`} checked={value.accepted}
      disabled={value.choice==='LOCATION' && !value.location?.name?.trim() && !value.location?.address?.trim()}
      onChange={e=>onChange({...value,accepted:e.target.checked})}/>Save this as my report, not document-verified information</label>
    <button type="button" onClick={()=>onChange(null)}>Remove clarification · Booking {index+1}</button>
    <p>We still need to find this place on the map before we can work out travel times.</p>
  </fieldset>;
}

function TravelDocumentsTab({
  tripId, memberId, onCommitmentSaved, onTripChanged, reviewDocumentId, onReviewStarted, onDocumentSettled,
}) {
  const baseUrl = `/api/trips/${tripId}/documents`;
  const [documents, setDocuments] = useState([]);
  const [loading, setLoading] = useState(true);
  const [file, setFile] = useState(null);
  const fileInput = useRef(null);
  const reviewDialog = useRef(null);
  const [selectedDocumentId, setSelectedDocumentId] = useState(null);
  const [reviewState, setReviewState] = useState('IDLE');
  const [reviewError, setReviewError] = useState('');
  const [proposal, setProposal] = useState([]);
  const [semanticReview, setSemanticReview] = useState(null);
  const [unsupportedNative, setUnsupportedNative] = useState(false),
    [originalDocumentUrl, setOriginalDocumentUrl] = useState(null);
  const [confirmationEnabled, setConfirmationEnabled] = useState(true);
  const [arrivalReviews, setArrivalReviews] = useState([]);
  const [bookingState, setBookingState] = useState(null),
    [bookingStateError, setBookingStateError] = useState('');
  const [bookingStateLoading, setBookingStateLoading] = useState(false),
    [bookingRevision, setBookingRevision] = useState(0);
  const [selectedBookingIndexes, setSelectedBookingIndexes] = useState([]),
    [reviewMessage, setReviewMessage] = useState('');
  const [correctionState, setCorrectionState] = useState({ ready: true });
  const [resetAcceptance, setResetAcceptance] = useState(0);
  const [correctionHistory, setCorrectionHistory] = useState([]);
  const [clarifications, setClarifications] = useState({});
  const correctionChanged = useCallback(value => setCorrectionState(value), []);
  const [confirmedBookings, setConfirmedBookings] = useState([]);
  const [confirmedBookingsLoading, setConfirmedBookingsLoading] = useState(false);
  const [reviewExtractionId, setReviewExtractionId] = useState(null);
  const [tripType, setTripType] = useState(null);
  const [members, setMembers] = useState([]);
  const [participantIds, setParticipantIds] = useState([]);
  const [busy, setBusy] = useState({});
  const [queueRequests, setQueueRequests] = useState({});
  const documentRefresh = useRef(null);
  const documentListController = useRef(null);
  const pendingActions = useRef(new Set());
  const reviewVersion = useRef(0);
  const bookingRequestVersion = useRef(0);
  const [actionErrors, setActionErrors] = useState({});
  const [tripDatesProblem, setTripDatesProblem] = useState(null);
  const [addedCounts, setAddedCounts] = useState({});
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const [readingDocumentId, setReadingDocumentId] = useState(null);

  useEffect(() => {
    const controller = new AbortController();
    documentListController.current = { baseUrl, controller };
    setLoading(true);
    setDocuments([]);
    setReviewState('IDLE');
    setSelectedDocumentId(null);
    setProposal([]);
    setCorrectionState({ ready: true });
    setBookingState(null);
    setSelectedBookingIndexes([]);
    setReviewMessage('');
    apiFetch(baseUrl, { signal: controller.signal })
      .then(response => readResponse(response, 'Unable to load documents.'))
      .then(data => setDocuments(Array.isArray(data) ? data : []))
      .catch(requestError => {
        if (!controller.signal.aborted) setError(requestError.message);
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => {
      controller.abort();
      reviewVersion.current += 1;
    };
  }, [baseUrl]);

  const reviewOpen = reviewState !== 'IDLE';
  useEffect(() => {
    if (!reviewOpen) return;
    reviewDialog.current.showModal();
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.body.style.overflow = previousOverflow;
    };
  }, [reviewOpen]);

  const refreshDocuments = useCallback(async () => {
    const selection = documentListController.current;
    if (selection?.baseUrl !== baseUrl) return;
    while (documentRefresh.current) {
      try {
        await documentRefresh.current;
      } catch {
        // The earlier refresh's error is shown by its own caller; this loop only waits for it to finish.
      }
    }
    if (selection.controller.signal.aborted) return;
    const request = (async () => {
      const data = await readResponse(await apiFetch(baseUrl, { signal: selection.controller.signal }), 'Unable to refresh documents.');
      if (!selection.controller.signal.aborted) setDocuments(Array.isArray(data) ? data : []);
    })();
    documentRefresh.current = request;
    try {
      await request;
    } finally {
      if (documentRefresh.current === request) documentRefresh.current = null;
    }
  }, [baseUrl]);

  const hasActiveDocuments = documents.some(document => ['QUEUED', 'PROCESSING'].includes(document.processingStatus));

  // Tells the app when the status poll sees a document finish, so the notification bell can update at once.
  const lastStatuses = useRef({});
  useEffect(() => {
    const finished = documents.some(item => ['QUEUED', 'PROCESSING'].includes(lastStatuses.current[item.id])
      && ['REVIEW_REQUIRED', 'FAILED'].includes(item.processingStatus));
    lastStatuses.current = Object.fromEntries(documents.map(item => [item.id, item.processingStatus]));
    if (finished) onDocumentSettled?.();
  }, [documents]);

  // A document notification opens that document's review once the list has loaded.
  useEffect(() => {
    if (reviewDocumentId == null || loading) return;
    if (documents.some(item => item.id === reviewDocumentId)) loadCurrentExtraction(reviewDocumentId);
    onReviewStarted?.();
  }, [reviewDocumentId, loading, documents]);

  useEffect(() => {
    const status = documents.find(item => item.id === readingDocumentId)?.processingStatus;
    const banner = readingBanner(status);
    if (readingDocumentId == null || banner === null || status === undefined) return;
    setMessage(banner);
    setReadingDocumentId(null);
  }, [documents, readingDocumentId]);

  useEffect(() => {
    if (!hasActiveDocuments) return;
    let stopped = false;
    let timer;
    async function poll() {
      try {
        const changingStatus = [...pendingActions.current].some(action => action.startsWith('process-') || action === 'confirm');
        if (!documentRefresh.current && !changingStatus) await refreshDocuments();
      } catch (requestError) {
        if (!stopped) console.warn('Unable to refresh document processing status:', requestError.message);
      } finally {
        if (!stopped) timer = setTimeout(poll, 2500);
      }
    }
    timer = setTimeout(poll, 2500);
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [hasActiveDocuments, refreshDocuments]);

  function clearMessages() {
    setActionErrors({});
    setTripDatesProblem(null);
    setError('');
    setMessage('');
    setReviewError('');
    setReviewState(current => (current === 'ERROR' ? 'IDLE' : current));
  }

  function closeReview() {
    reviewVersion.current += 1;
    bookingRequestVersion.current += 1;
    setReviewState('IDLE');
    setUnsupportedNative(false);
    setOriginalDocumentUrl(null);
    setSelectedDocumentId(null);
    setReviewError('');
    setActionErrors(current => ({ ...current, confirm: '' }));
    setProposal([]);
    setBookingState(null);
    setBookingStateError('');
    setSelectedBookingIndexes([]);
    setBookingStateLoading(false);
    setReviewMessage('');
    setCorrectionState({ ready: true });
    setCorrectionHistory([]);
    setClarifications({});
    setConfirmedBookings([]);
    setConfirmedBookingsLoading(false);
    setTripType(null);
    setMembers([]);
    setParticipantIds([]);
  }

  async function openOriginalDocument() {
    try {
      const result = await readResponse(await apiFetch(`${baseUrl}/${selectedDocumentId}/download-url`), 'Original document unavailable.');
      const url = new URL(result.url);
      if (url.protocol !== 'https:') throw new Error('Original document link is invalid.');
      setOriginalDocumentUrl(url.href);
    } catch (error) {
      setReviewError(error.message || 'Original document unavailable.');
    }
  }

  async function loadCurrentExtraction(documentId) {
    clearMessages();
    closeReview();
    setSelectedDocumentId(documentId);
    const version = reviewVersion.current;
    setReviewState('LOADING');
    try {
      const data = await readResponse(await apiFetch(`${baseUrl}/${documentId}/extraction`), 'Unable to load document for review.');
      if (version !== reviewVersion.current) return;
      if (data?.documentId !== documentId) {
        throw new Error('The server returned a different document than requested.');
      }
      if (data.extractionSchemaVersion === 4 || data.extractedData?.schemaVersion === 4) {
        setUnsupportedNative(true);
        setSemanticReview(null);
        setProposal([]);
        setBookingState(null);
        setConfirmationEnabled(false);
        setReviewState('READY');
        return;
      }
      const tour = isAttractionTour(data.documentType);
      if (data.documentType !== 'FLIGHT_CONFIRMATION' && !tour) {
        throw new Error('Review is not implemented for this document type.');
      }
      const schemaVersion = data.extractionSchemaVersion ?? data.extractedData?.schemaVersion ?? 1;
      if (tour && ![1, 2, 3].includes(schemaVersion)) throw new Error('Unsupported extraction version. Reload document review.');
      const semantic = tour && schemaVersion >= 2;
      const v3 = semantic && schemaVersion === 3;
      if (semantic && !Array.isArray(data.semanticReview?.bookings))
        throw new Error('The semantic review contract is unavailable. Reload this extraction.');
      if (
        v3 &&
        (data.semanticReview.schemaVersion !== 3 ||
          data.semanticReview.documentId !== documentId ||
          data.semanticReview.extractionId !== data.extractionId ||
          !['tour-semantic-3.4'].includes(data.semanticReview.serverProvenance?.promptVersion) ||
          !Array.isArray(data.semanticReview.supplementalFacts) ||
          data.semanticReview.bookings.some(
            (b, i) => b.bookingIndex !== i || b.originalFactsV3?.bookingIndex !== i || !Array.isArray(b.originalFactsV3?.conditions)
          ))
      )
        throw new Error('The v3 review contract is unsupported or incomplete. Reload this extraction.');
      const v3Enabled =
        v3 &&
        ['tour-semantic-3.4'].includes(data.semanticReview.serverProvenance?.promptVersion) &&
        data.semanticReview.bookings.every(b => b.proposal?.booking && Array.isArray(b.proposal.unresolvedFields)) &&
        (data.semanticReview.lifecycleClarificationSupported === true ||
          (data.confirmationSupported === true &&
            data.semanticReview.confirmationSupported === true &&
            data.semanticReview.bookings.every(b => ['ACTIVE_ELIGIBLE', 'HISTORICAL'].includes(b.eligibility?.disposition)) &&
            data.semanticReview.bookings.some(b => b.eligibility?.disposition === 'ACTIVE_ELIGIBLE')));
      let currentBookingState = null;
      if (v3Enabled) {
        try {
          currentBookingState = validateBookingState(
            await getBookingState(baseUrl, documentId),
            documentId,
            data.extractionId,
            data.semanticReview.bookings.map(b => b.bookingIndex)
          );
        } catch (failure) {
          if (version !== reviewVersion.current) return;
          setBookingStateError(failure.message);
        }
        if (version !== reviewVersion.current) return;
      }
      const groups = tour
        ? v3 && !v3Enabled
          ? []
          : semantic
            ? data.semanticReview.bookings.map(b => b.proposal.booking)
            : data?.extractedData?.bookings
        : data?.extractedData?.reservations;
      if (!Array.isArray(groups)) {
        throw new Error('Unable to review this document. Reprocess it and try again.');
      }
      if (tour && (!v3 || v3Enabled) && documents.find(document => document.id === documentId)?.processingStatus !== 'PROCESSED') {
        const [trip, tripMembers] = await Promise.all([
          apiFetch(`/api/trips/${tripId}`).then(response => readResponse(response, 'Unable to load trip.')),
          apiFetch(`/api/trips/${tripId}/members`).then(response => readResponse(response, 'Unable to load trip members.')),
        ]);
        if (version !== reviewVersion.current) return;
        setTripType(trip.tripType);
        setMembers(Array.isArray(tripMembers) ? tripMembers : []);
      }
      let linked = [];
      if (
        tour &&
        (documents.find(document => document.id === documentId)?.processingStatus === 'PROCESSED' ||
          currentBookingState?.bookings.some(b => b.status === 'CONFIRMED'))
      ) {
        try {
          const bookings = await readResponse(
            await apiFetch(`/api/trips/${tripId}/reservations`),
            'Unable to load confirmed booking endpoints.'
          );
          linked = bookings.filter(booking => booking.confirmedBookingSource?.extractionId === data.extractionId);
        } catch (failure) {
          if (version !== reviewVersion.current) return;
          setActionErrors(current => ({ ...current, endpoint: failure.message }));
        }
        if (version !== reviewVersion.current) return;
      }
      if (tour && (v3Enabled || documents.find(document => document.id === documentId)?.processingStatus === 'PROCESSED')) {
        try {
          const history = await readResponse(
            await apiFetch(`${baseUrl}/${documentId}/correction-reviews`),
            'Unable to load correction provenance.'
          );
          if (version !== reviewVersion.current) return;
          setCorrectionHistory(Array.isArray(history) ? history : []);
        } catch (failure) {
          if (version !== reviewVersion.current) return;
          setActionErrors(current => ({ ...current, endpoint: `Correction provenance unavailable: ${failure.message}` }));
        }
      }
      setConfirmedBookings(linked);
      setSemanticReview(semantic ? data.semanticReview : null);
      setBookingState(currentBookingState);
      setSelectedBookingIndexes([]);
      setConfirmationEnabled(!semantic || (v3 ? v3Enabled : data.confirmationSupported === true));
      setReviewExtractionId(data.extractionId);
      setArrivalReviews(
        tour
          ? groups.map((booking, index) => {
              const source = semantic ? data.semanticReview.bookings[index] : null;
              const evidence = data.arrivalReview?.find(item => item.bookingIndex === index);
              return {
                bookingIndex: index,
                requiredArrivalLocal: source ? source.proposal.requiredArrivalLocal : (evidence?.requiredArrivalLocal ?? null),
                timeZone: evidence?.timeZone || booking?.timezone || '',
                issue: source ? source.proposal.unresolvedFields.join(', ') : evidence?.issue || '',
                candidate:
                  source?.calculatedArrivalLocal || data.arrivalCandidates?.find(c => c.bookingIndex === index)?.requiredArrivalLocal,
              };
            })
          : []
      );
      setProposal(
        tour
          ? groups.map((booking, index) => ({
              ...booking,
              initialEndingLocationChoice: semantic
                ? data.semanticReview.bookings[index].proposal.endingLocationChoice
                : data.endingLocationReview?.find(item => item.bookingIndex === index)?.choice,
            }))
          : groups.map(group => ({
              ...group,
              segments: Array.isArray(group?.segments) ? group.segments.map(segment => segment ?? {}) : [],
            }))
      );
      setReviewState('READY');
    } catch (requestError) {
      if (version !== reviewVersion.current) return;
      setReviewError(requestError.message || 'Unable to load document for review.');
      setReviewState('ERROR');
    }
  }

  async function runAction(action, callback) {
    if (pendingActions.current.has(action)) return;
    pendingActions.current.add(action);
    setBusy(current => ({ ...current, [action]: true }));
    clearMessages();
    try {
      await callback();
    } catch (requestError) {
      if (action === 'confirm' && requestError.status === 409) setResetAcceptance(value => value + 1);
      if (action === 'confirm' && requestError.code === TRIP_DATES_CODE && requestError.problem?.outsideBookings) {
        setTripDatesProblem(requestError.problem);
        return;
      }
      setActionErrors(current => ({
        ...current,
        [action]: requestError.message || 'Unable to complete this action.',
      }));
    } finally {
      pendingActions.current.delete(action);
      setBusy(current => ({ ...current, [action]: false }));
    }
  }

  function upload(event) {
    event.preventDefault();
    if (!file) return;
    runAction('upload', async () => {
      const uploaded = await uploadDocument(baseUrl, file);
      setFile(null);
      if (fileInput.current) fileInput.current.value = '';
      setMessage('Document uploaded successfully.');
      try {
        await refreshDocuments();
      } catch (refreshError) {
        setError(`Document uploaded successfully, but the document list could not be refreshed: ${refreshError.message}`);
      }
      if (uploaded?.id == null) return;
      processDocument(uploaded.id);
      setMessage('Document uploaded. Reading it now…');
      setReadingDocumentId(uploaded.id);
    });
  }

  function processDocument(documentId) {
    closeReview();
    runAction(`process-${documentId}`, async () => {
      setQueueRequests(current => ({ ...current, [documentId]: true }));
      let data;
      try {
        data = await readResponse(await apiFetch(`${baseUrl}/${documentId}/process`, { method: 'POST' }), 'Unable to process document.');
        if (data?.documentId !== documentId) {
          throw new Error('The server returned a processing result for a different document.');
        }
      } catch (requestError) {
        setQueueRequests(current => ({ ...current, [documentId]: false }));
        try {
          await refreshDocuments();
        } catch {
        }
        throw requestError;
      }
      setQueueRequests(current => ({ ...current, [documentId]: false }));
      setDocuments(current =>
        current.map(document =>
          document.id === documentId
            ? {
                ...document,
                processingStatus: data.processingStatus,
                documentType: data.documentType,
                processingFailureCount: 0,
                processingLastErrorCode: null,
                processingFailedAt: null,
              }
            : document
        )
      );
      await refreshDocuments();
    });
  }

  async function refreshBookingState() {
    const version = reviewVersion.current,
      requestVersion = ++bookingRequestVersion.current,
      documentId = selectedDocumentId,
      extractionId = reviewExtractionId;
    setSelectedBookingIndexes([]);
    setCorrectionState({ ready: true });
    setResetAcceptance(v => v + 1);
    setBookingStateLoading(true);
    setBookingStateError('');
    try {
      const result = validateBookingState(
        await getBookingState(baseUrl, documentId),
        documentId,
        extractionId,
        semanticReview.bookings.map(b => b.bookingIndex)
      );
      if (version !== reviewVersion.current || requestVersion !== bookingRequestVersion.current) return null;
      setBookingState(result);
      setBookingRevision(v => v + 1);
      if (result.bookings.some(row => row.status === 'CONFIRMED')) {
        setConfirmedBookingsLoading(true);
        try {
          const linked = await readResponse(await apiFetch(`/api/trips/${tripId}/reservations`), 'Unable to load current saved bookings.');
          if (version !== reviewVersion.current || requestVersion !== bookingRequestVersion.current) return null;
          setConfirmedBookings(linked.filter(booking => booking.confirmedBookingSource?.extractionId === extractionId));
        } finally {
          if (version === reviewVersion.current && requestVersion === bookingRequestVersion.current) setConfirmedBookingsLoading(false);
        }
      }
      const history = await readResponse(
        await apiFetch(`${baseUrl}/${documentId}/correction-reviews`),
        'Unable to load correction history.'
      );
      if (version !== reviewVersion.current || requestVersion !== bookingRequestVersion.current) return null;
      setCorrectionHistory(Array.isArray(history) ? history : []);
      setDocuments(current => current.map(d => (d.id === documentId ? { ...d, processingStatus: result.documentStatus } : d)));
      return result;
    } catch (failure) {
      if (version === reviewVersion.current && requestVersion === bookingRequestVersion.current) {
        setBookingStateError(failure.message);
        setBookingState(null);
      }
      throw failure;
    } finally {
      if (version === reviewVersion.current && requestVersion === bookingRequestVersion.current) setBookingStateLoading(false);
    }
  }
  async function staleBookingState() {
    setReviewMessage('Booking information changed. Review the refreshed state and select bookings again; nothing was retried.');
    try {
      await refreshBookingState();
    } catch {
    }
  }
  async function lifecycleSaved(result) {
    const version = reviewVersion.current;
    validateBookingState(
      result,
      selectedDocumentId,
      reviewExtractionId,
      semanticReview.bookings.map(b => b.bookingIndex)
    );
    setBookingState(result);
    setSelectedBookingIndexes([]);
    setReviewMessage('Lifecycle clarification accepted. No reservation was created.');
    try {
      await refreshBookingState();
      await refreshDocuments();
    } catch (failure) {
      if (version !== reviewVersion.current) return;
      setReviewMessage(
        'Lifecycle clarification was accepted, but current state could not be refreshed. Refresh booking state before continuing.'
      );
      throw failure;
    }
  }
  function confirmSelected() {
    if (
      !bookingReady ||
      selectedBookingIndexes.length === 0 ||
      selectedBookingIndexes.some(i => !selectableBookingIndexes.includes(i)) ||
      !correctionState.ready ||
      !clarificationsReady ||
      (tripType === 'GROUP' && participantIds.length === 0)
    )
      return;
    const version = reviewVersion.current,
      documentId = selectedDocumentId,
      selected = [...selectedBookingIndexes];
    runAction('confirm', async () => {
      let result;
      try {
        result = await readResponse(
          await apiFetch(`${baseUrl}/${documentId}/confirm`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              participantIds,
              extractionId: reviewExtractionId,
              selectedBookingIndexes: selected,
              acceptedStateToken: bookingState.acceptedStateToken,
              ...(correctionState.correctionAcceptance ? { correctionAcceptance: correctionState.correctionAcceptance } : {}),
              ...(Object.keys(clarifications).some(i => selected.includes(Number(i)))
                ? {
                    endpointClarifications: Object.entries(clarifications)
                      .filter(([i]) => selected.includes(Number(i)))
                      .map(([i, v]) => ({
                        bookingIndex: Number(i),
                        choice: v.choice,
                        location: v.choice === 'LOCATION' ? v.location : null,
                      })),
                  }
                : {}),
            }),
          }),
          'Unable to confirm selected bookings.'
        );
      } catch (failure) {
        if (version !== reviewVersion.current) return;
        if (failure.status === 409) await staleBookingState();
        throw failure;
      }
      if (version !== reviewVersion.current) return;
      rememberAdded(documentId, result?.reservationIds?.length);
      setSelectedBookingIndexes([]);
      setClarifications({});
      setCorrectionState({ ready: true });
      setResetAcceptance(v => v + 1);
      const success = `Confirmed Booking${selected.length > 1 ? 's' : ''} ${selected
        .map(i => i + 1)
        .join(', ')}. Other bookings were not automatically confirmed.`;
      setReviewMessage(success);
      try {
        await refreshBookingState();
        await refreshDocuments();
      } catch (failure) {
        if (version !== reviewVersion.current) return;
        setBookingStateError(
          `Confirmation succeeded, but current state could not be refreshed: ${failure.message}. Refresh before continuing.`
        );
        return;
      }
      if (version !== reviewVersion.current) return;
      if (
        !Array.isArray(result?.confirmedBookingIndexes) ||
        result.confirmedBookingIndexes.length !== selected.length ||
        result.confirmedBookingIndexes.some(i => !selected.includes(i))
      )
        setActionErrors(current => ({
          ...current,
          confirm:
            'The confirmation response did not identify the requested bookings. Inspect the refreshed receipt state before continuing.',
        }));
      if (onCommitmentSaved)
        try {
          await onCommitmentSaved();
        } catch (failure) {
          setActionErrors(current => ({ ...current, confirm: `${success} Itinerary refresh failed: ${failure.message}` }));
        }
    });
  }
  function acceptedLifecycle(index) {
    for (const review of correctionHistory.filter(r => r.acceptedAt && r.extractionId === reviewExtractionId)) {
      try {
        const change = JSON.parse(review.changesJson).find(c => c.bookingIndex === index && c.field === 'lifecycle');
        if (change) return { ...change.proposedValue, actor: review.acceptedBy, at: review.acceptedAt };
      } catch {
      }
    }
    return null;
  }
  function acceptedLifecycleDetails(index) {
    const declaration = acceptedLifecycle(index);
    return declaration ? (
      <p>
        Accepted booking-status clarification: {declaration.state} · {declaration.reason} · {formatTimestamp(declaration.at)}
      </p>
    ) : null;
  }
  function historicalAfterAcceptance(booking) {
    const declaration = acceptedLifecycle(booking.bookingIndex);
    return declaration ? ['CANCELLED', 'SUPERSEDED'].includes(declaration.state) : booking.eligibility?.disposition === 'HISTORICAL';
  }
  function confirmedEndpointDetails(index) {
    const confirmed = confirmedBookings.find(item => item.confirmedBookingSource.bookingIndex === index);
    return (
      <div className="document-form-grid" aria-label={`Current booking information · Booking ${index + 1}`}>
        {confirmed && (
          <>
            <div>
              Activity
              <br />
              <span>{confirmed.name}</span>
            </div>
            {debugOn() && <div>
              Itinerary status
              <br />
              <span>{confirmed.status || 'Not established'} (separate from document booking status)</span>
            </div>}
            <div>
              Provider and reference
              <br />
              <span>
                {confirmed.provider || 'Not established'} · {confirmed.confirmationNumber || 'Not established'}
              </span>
            </div>
            <div>
              Meeting point
              <br />
              <span>
                {[confirmed.structuredLocation?.name, confirmed.structuredLocation?.address].filter(Boolean).join(' — ') ||
                  'Not established'}
              </span>
            </div>
            <div>
              Starts and ends
              <br />
              <span>
                {formatDayTime(confirmed.startDateTime)} → {formatDayTime(confirmed.endDateTime)} {confirmed.scheduleTimeZone || ''}
              </span>
            </div>
            <div>
              Arrive by
              <br />
              <span>{confirmed.requiredArrivalAt ? formatInBookingZone(confirmed.requiredArrivalAt, confirmed.scheduleTimeZone)
                : 'Not established'}</span>
            </div>
          </>
        )}
        <div>
          Where it ends
          <br />
          <span>
            {!confirmed
              ? confirmedBookingsLoading
                ? 'Loading saved booking…'
                : 'Current booking information unavailable'
              : confirmed.endingLocationSource === 'UNKNOWN'
                ? 'Unknown / not confirmed'
                : confirmed.endingLocation
                  ? [confirmed.endingLocation.name, confirmed.endingLocation.address].filter(Boolean).join(' — ')
                  : confirmed.endingPlaceId
                    ? 'Confirmed selected place (name not stored)'
                    : 'Unknown / not confirmed'}
          </span>
        </div>
        {confirmed?.endpointUpdate && (
          <div>
            Change to where it ends
            <br />
            <span>
              {confirmed.endpointUpdate.provenance === 'USER_REPORTED_ENDPOINT_AMENDMENT'
                ? 'Changed by you; not checked against the document'
                : 'Map details added to the same place'}{' '}
              {debugOn() ? ` · actor ${confirmed.endpointUpdate.actorId}`
                : ''} · {formatTimestamp(confirmed.endpointUpdate.reportedAt)}
            </span>
          </div>
        )}
        {confirmed?.endpointClarification && (
          <div>
            Where you first said it ends
            <br />
            <span>
              Reported by you, not checked against the document ·{' '}
              {confirmed.endpointClarification.reportedName || confirmed.endpointClarification.choice}{' '}
              {confirmed.endpointClarification.reportedAddress || ''}{debugOn()
                ? ` · actor ${confirmed.endpointClarification.actorId}` : ''} ·{' '}
              {formatTimestamp(confirmed.endpointClarification.reportedAt)}
            </span>
          </div>
        )}
        {confirmed?.endingLocationSource && (
          <div>
            How the ending place was confirmed
            <br />
            <span>{endingConfirmationText(confirmed.endingLocationSource, debugOn())}</span>
          </div>
        )}
        {confirmed?.endingLocationReviewedAt && (
          <div>
            Reviewed
            <br />
            <span>{formatDayTime(confirmed.endingLocationReviewedAt)}</span>
          </div>
        )}
      </div>
    );
  }
  function rememberAdded(documentId, count) {
    if (!Number.isInteger(count) || count < 1) return;
    setAddedCounts(current => ({ ...current, [documentId]: (current[documentId] || 0) + count }));
  }
  function confirmedLabel(documentId) {
    const count = addedCounts[documentId];
    if (!count) return 'Confirmed';
    return `Confirmed — ${count} ${count === 1 ? 'booking' : 'bookings'} added to your itinerary`;
  }
  function retryConfirm() {
    setTripDatesProblem(null);
    if (partialReview) confirmSelected();
    else confirm({ preventDefault() {} });
  }
  function confirm(event) {
    event.preventDefault();
    if (partialReview) {
      confirmSelected();
      return;
    }
    if (selectedDocumentId == null || reviewState !== 'READY' || !complete) {
      setActionErrors(current => ({ ...current, confirm: 'Open a document for review before confirming.' }));
      return;
    }
    if (
      !confirmationEnabled ||
      (semanticReview?.schemaVersion === 3 && !lifecycleConfirmationReady) ||
      (tour && (!correctionState.ready || semanticNeedsCorrection)) ||
      historical ||
      (tour && tripType === 'GROUP' && participantIds.length === 0)
    )
      return;
    if (tour && !clarificationsReady) return;
    const documentId = selectedDocumentId;
    const version = reviewVersion.current;
    runAction('confirm', async () => {
      const confirmed = await readResponse(
        await apiFetch(`${baseUrl}/${documentId}/confirm`, {
          method: 'POST',
          ...(tour
            ? {
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                  participantIds,
                  extractionId: reviewExtractionId,
                  ...(correctionState.correctionAcceptance ? { correctionAcceptance: correctionState.correctionAcceptance } : {}),
                  ...(Object.keys(clarifications).length
                    ? {
                        endpointClarifications: Object.entries(clarifications).map(([index, value]) => ({
                          bookingIndex: Number(index),
                          choice: value.choice,
                          location: value.choice === 'LOCATION' ? value.location : null,
                        })),
                      }
                    : {}),
                }),
              }
            : {}),
        }),
        tour ? 'Unable to confirm attraction/tour booking.' : 'Unable to confirm flight reservation.'
      );
      if (version !== reviewVersion.current) return;
      rememberAdded(documentId, confirmed?.reservationIds?.length);
      const successMessage = tour
        ? semanticReview?.schemaVersion === 3
          ? 'Active bookings saved; historical source records retained'
          : 'Attraction/tour reservation saved'
        : 'Flight reservation saved';
      setMessage(successMessage);
      setDocuments(current =>
        current.map(document => (document.id === documentId ? { ...document, processingStatus: 'PROCESSED' } : document))
      );
      closeReview();
      try {
        await refreshDocuments();
      } catch (refreshError) {
        setError(`${successMessage}, but the document list could not be refreshed: ${refreshError.message}`);
      }
      if (tour && onCommitmentSaved) {
        try {
          await onCommitmentSaved();
        } catch (refreshError) {
          setError(`${successMessage}, but the itinerary could not be refreshed: ${refreshError.message}`);
        }
      }
    });
  }

  const tour = isAttractionTour(documents.find(document => document.id === selectedDocumentId)?.documentType);
  const v3Review = semanticReview?.schemaVersion === 3;
  const partialReview = v3Review && confirmationEnabled && ['tour-semantic-3.4'].includes(semanticReview.serverProvenance.promptVersion);
  const bookingReady = partialReview && !!bookingState && !bookingStateLoading && !bookingStateError;
  const lifecycleFacts = useMemo(
    () => (v3Review ? semanticReview.bookings.map(b => b.originalFactsV3.lifecycle) : null),
    [semanticReview, v3Review]
  );
  const acceptedLifecyclePreview = correctionState.lifecyclePreview;
  const effectiveLifecycleRows = acceptedLifecyclePreview?.bookings || semanticReview?.bookings;
  const eligibleBookingIndexes = v3Review
    ? partialReview && bookingState
      ? bookingState.bookings
          .filter(b => b.status === 'PENDING_ACTIVE' && b.eligibility.disposition === 'ACTIVE_ELIGIBLE')
          .map(b => b.bookingIndex)
      : effectiveLifecycleRows.filter(b => b.eligibility?.disposition === 'ACTIVE_ELIGIBLE').map(b => b.bookingIndex)
    : null;
  const selectableBookingIndexes = bookingReady
    ? bookingState.bookings
        .filter(b =>
          canSelectBooking(
            b,
            acceptedLifecyclePreview?.bookings.find(p => p.bookingIndex === b.bookingIndex)
          )
        )
        .map(b => b.bookingIndex)
    : [];
  const mutableBookingIndexes = partialReview
    ? bookingState?.bookings.filter(b => !b.status.startsWith('CONFIRMED')).map(b => b.bookingIndex) || []
    : null;
  const effectiveBookings = useMemo(
    () =>
      bookingState
        ? semanticReview.bookings.map(source => {
            const b = bookingState.bookings.find(row => row.bookingIndex === source.bookingIndex);
            return {
              ...b.effectiveBooking,
              requiredArrivalLocal: b.requiredArrivalLocal,
              ...(b.acceptedLifecycle ? { lifecycle: b.acceptedLifecycle } : {}),
            };
          })
        : null,
    [bookingState, semanticReview]
  );
  const candidateBookings = correctionState.effective || (partialReview && effectiveBookings ? effectiveBookings : proposal);
  const relevantClarifications = Object.entries(clarifications).filter(
    ([i]) => !partialReview || selectedBookingIndexes.includes(Number(i))
  );
  const clarificationConflict = relevantClarifications.some(
    ([i]) => correctionState.endpointIndices?.includes(Number(i)) && !correctionState.unknownEndpointIndices?.includes(Number(i))
  );
  const clarificationsReady = !clarificationConflict && relevantClarifications.every(([, v]) => v.accepted);
  const lifecycleConfirmationReady = partialReview
    ? bookingReady
    : !v3Review ||
      (acceptedLifecyclePreview ? acceptedLifecyclePreview.confirmationAllowed === true : semanticReview.confirmationSupported === true);
  const complete = tour
    ? partialReview
      ? true
      : isCompleteAttractionTour(v3Review ? candidateBookings.filter((_, i) => eligibleBookingIndexes.includes(i)) : candidateBookings)
    : isComplete(proposal);
  const v3ReadOnly = v3Review && !confirmationEnabled;
  const semanticNeedsCorrection =
    !partialReview &&
    semanticReview?.bookings.some(
      b => (!v3Review || b.eligibility?.disposition === 'ACTIVE_ELIGIBLE') && b.proposal?.unresolvedFields.length > 0
    ) &&
    !correctionState.correctionAcceptance;
  const historical = !tour && isHistorical(proposal);
  const selectedDocument = documents.find(document => document.id === selectedDocumentId);
  const readOnly =
    (partialReview ? bookingState?.documentStatus : null) === 'PROCESSED' || selectedDocument?.processingStatus === 'PROCESSED';
  const statusLabels = {
    UPLOADED: 'Uploaded',
    PROCESSING: 'Processing...',
    REVIEW_REQUIRED: 'Ready to review',
    FAILED: 'Processing failed',
    PROCESSED: 'Confirmed',
    QUEUED: 'Queued',
  };

  return (
    <section className="travel-documents" aria-label="Travel Documents">
      <form className="document-upload" onSubmit={upload}>
        <label htmlFor="travel-document-file">Upload PDF, JPEG, or PNG</label>
        <input
          id="travel-document-file"
          ref={fileInput}
          type="file"
          accept="application/pdf,image/jpeg,image/png"
          disabled={!!busy.upload || !!busy.confirm}
          onChange={event => setFile(event.target.files?.[0] ?? null)}
        />
        <button type="submit" disabled={!file || !!busy.upload || !!busy.confirm}>
          {busy.upload ? 'Uploading...' : 'Upload'}
        </button>
      </form>

      {message && (
        <p className="document-success" role="status">
          {message}
        </p>
      )}
      {error && (
        <p className="status-message error" role="alert">
          {error}
        </p>
      )}
      {actionErrors.upload && (
        <p className="status-message error" role="alert">
          {actionErrors.upload}
        </p>
      )}
      {loading && <p className="status-message">Loading documents...</p>}

      <div className="document-list">
        {!loading && documents.length === 0 && <p className="empty-message">No documents uploaded.</p>}
        {documents.map(document => {
          const processing = !!busy[`process-${document.id}`] || document.processingStatus === 'PROCESSING';
          return (
            <article className="document-card" key={document.id}>
              <h2>{document.originalFileName}</h2>
              <p className="document-status">
                {queueRequests[document.id]
                  ? 'Queuing...'
                  : document.processingStatus === 'QUEUED' && document.processingFailureCount > 0
                    ? 'Retry scheduled'
                    : (document.processingStatus === 'PROCESSING' && document.progressText) ||
                      (document.processingStatus === 'PROCESSED' ? confirmedLabel(document.id) : statusLabels[document.processingStatus]) ||
                      'Unknown status'}
              </p>
              <p className="document-status">Uploaded {formatTimestamp(document.uploadedAt)}</p>
              <div className="document-actions">
                {document.processingStatus === 'FAILED' && (
                  <p className="muted">
                    This processing attempt has stopped. Any earlier extracted details are preserved.
                    {document.processingLastErrorCode === 'INVALID_EXTRACTION' &&
                      ' The extraction could not produce valid booking details.'}
                    {document.processingLastErrorCode === 'RETRIES_EXHAUSTED' && ' Automatic retries have been exhausted.'}
                    {document.processingLastErrorCode === 'EXTRACTION_TIMEOUT' &&
                      ' Document extraction timed out. Automatic processing has stopped. ' +
                        'Try again later, or contact support if the problem continues.'}
                  </p>
                )}
                {document.processingStatus === 'QUEUED' && document.processingFailureCount > 0 && (
                  <p className="muted">
                    {document.processingLastErrorCode === 'EXTRACTION_TIMEOUT'
                      ? 'Document extraction timed out. One automatic retry is scheduled.'
                      : 'A previous attempt failed; awaiting automatic retry.'}
                  </p>
                )}
                {!processing && document.processingStatus === 'REVIEW_REQUIRED' && (
                  <button
                    type="button"
                    disabled={!!busy.confirm || (selectedDocumentId === document.id && reviewState === 'LOADING')}
                    onClick={() => loadCurrentExtraction(document.id)}
                  >
                    Review extracted details
                  </button>
                )}
                {document.processingStatus === 'PROCESSED' && (
                  <button
                    type="button"
                    disabled={!!busy.confirm || (selectedDocumentId === document.id && reviewState === 'LOADING')}
                    onClick={() => loadCurrentExtraction(document.id)}
                  >
                    View details
                  </button>
                )}
                {!processing && ['UPLOADED', 'FAILED', 'REVIEW_REQUIRED'].includes(document.processingStatus) && (
                  <button type="button" disabled={!!busy.confirm} onClick={() => processDocument(document.id)}>
                    {document.processingStatus === 'REVIEW_REQUIRED'
                      ? 'Reprocess'
                      : document.processingStatus === 'FAILED'
                        ? 'Retry'
                        : 'Process'}
                  </button>
                )}
              </div>
              {actionErrors[`process-${document.id}`] && (
                <p className="status-message error" role="alert">
                  {actionErrors[`process-${document.id}`]}
                </p>
              )}
            </article>
          );
        })}
      </div>

      {reviewOpen && (
        <dialog
          ref={reviewDialog}
          className="document-review-modal"
          aria-labelledby="document-review-title"
          onCancel={event => {
            event.preventDefault();
            if (!busy.confirm) closeReview();
          }}
          onClick={event => {
            if (event.target !== event.currentTarget || busy.confirm) return;
            const bounds = event.currentTarget.getBoundingClientRect();
            if (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom)
              closeReview();
          }}
        >
          <header className="document-review-header">
            <div>
              <h2 id="document-review-title">
                {unsupportedNative
                  ? 'Review extracted details'
                  : readOnly
                    ? tour
                      ? 'Booking details'
                      : 'Flight details'
                    : 'Review extracted details'}
              </h2>
              {!readOnly && <p>{selectedDocument?.originalFileName}</p>}
            </div>
            <button type="button" aria-label="Close review" disabled={!!busy.confirm} onClick={closeReview}>
              ×
            </button>
          </header>
          <div className="document-review-body">
            {reviewState === 'LOADING' && (
              <p className="status-message" role="status">
                Loading...
              </p>
            )}
            {reviewState === 'ERROR' && reviewError && (
              <p className="status-message error" role="alert">
                {reviewError}
              </p>
            )}
            {reviewState === 'READY' && unsupportedNative && (
              <section className="flight-review">
                <div className="document-review-content">
                  <p role="status">Review is unavailable for this extraction format. You can view the original document.</p>
                  {reviewError && <p role="alert">{reviewError}</p>}
                  {originalDocumentUrl && (
                    <a href={originalDocumentUrl} target="_blank" rel="noopener noreferrer">
                      Open original document
                    </a>
                  )}
                </div>
                <div className="document-review-actions">
                  {!originalDocumentUrl && (
                    <button type="button" onClick={openOriginalDocument}>
                      View original document
                    </button>
                  )}
                  <button type="button" onClick={closeReview}>
                    Close
                  </button>
                </div>
              </section>
            )}
            {reviewState === 'READY' && !unsupportedNative && (selectedDocument?.processingStatus === 'REVIEW_REQUIRED' || readOnly) && (
              <form className="flight-review" onSubmit={confirm}>
                <div className="document-review-content">
                  {!readOnly && !confirmationEnabled && (
                    <p role="status">
                      Semantic confirmation and correction submission remain disabled pending evaluation and activation approval.
                    </p>
                  )}
                  {v3ReadOnly && (
                    <p>
                      V3 source review is read-only.{' '}
                      {readOnly
                        ? 'Current authoritative booking information is shown separately from original AI evidence.'
                        : 'Corrections and confirmation are unavailable; ' +
                          'these facts have not been accepted as authoritative booking information.'}
                    </p>
                  )}
                  {!readOnly && !v3Review && !v3ReadOnly && (
                    <p>
                      Review the booking details before saving.{' '}
                      {tour ? 'Use Correct details to review a reading error.' : 'If details are missing or wrong, reprocess the document.'}
                    </p>
                  )}
                  {!readOnly && !v3ReadOnly && !complete && (
                    <p className="status-message error" role="alert">
                      Some required {tour ? 'booking' : 'flight'} details could not be extracted from this document.
                    </p>
                  )}
                  {!readOnly && historical && (
                    <p className="status-message error" role="alert">
                      This flight reservation is historical and cannot be saved.
                    </p>
                  )}
                  {v3Review ? (
                    <>
                      {!partialReview &&
                        !readOnly &&
                        !lifecycleConfirmationReady &&
                        effectiveLifecycleRows.some(b => b.eligibility?.disposition === 'REQUIRES_REVIEW') && (
                          <p role="status">Clarify the booking status before confirming.</p>
                        )}
                      {!partialReview && !readOnly && effectiveLifecycleRows.every(b => b.eligibility?.disposition === 'HISTORICAL') && (
                        <p role="status">Historical bookings cannot be confirmed.</p>
                      )}
                      {semanticReview.bookings.length > 1 && (
                        <nav className="document-booking-links" aria-label="Bookings in this document">
                          {semanticReview.bookings.map(booking => (
                            <a key={booking.bookingIndex} href={`#document-booking-${booking.bookingIndex}`}>
                              Booking {booking.bookingIndex + 1}
                            </a>
                          ))}
                        </nav>
                      )}
                      {semanticReview.bookings.map(booking => (
                        <fieldset
                          className="reservation-block"
                          id={`document-booking-${booking.bookingIndex}`}
                          tabIndex={-1}
                          key={booking.bookingIndex}
                        >
                          <legend>Booking {booking.bookingIndex + 1}</legend>
                          <TourBookingDetails
                            review={booking}
                            currentState={bookingState?.bookings.find(row => row.bookingIndex === booking.bookingIndex)}
                            confirmationControls={
                              partialReview &&
                              bookingState?.bookings
                                .filter(b => b.bookingIndex === booking.bookingIndex)
                                .map(row => (
                                  <section key={row.bookingIndex} aria-label={`Confirmation state · Booking ${row.bookingIndex + 1}`}>
                                    <p>{bookingStatusLabels[row.status]}</p>
                                    {row.acceptedLifecycle && (
                                      <p>
                                        Clarified status: {row.acceptedLifecycle.state} · {row.acceptedLifecycle.reason}
                                      </p>
                                    )}
                                    {row.schedulingBlockCode && <p role="status">{schedulingBlockMessage(row.schedulingBlockCode)}</p>}
                                    {!readOnly && (
                                      <label>
                                        <input
                                          type="checkbox"
                                          aria-label={`Select Booking ${row.bookingIndex + 1} for confirmation`}
                                          checked={selectedBookingIndexes.includes(row.bookingIndex)}
                                          disabled={
                                            !bookingReady ||
                                            !!busy.confirm ||
                                            !correctionState.ready ||
                                            !selectableBookingIndexes.includes(row.bookingIndex)
                                          }
                                          onChange={e =>
                                            setSelectedBookingIndexes(current =>
                                              e.target.checked
                                                ? [...current, row.bookingIndex]
                                                : current.filter(i => i !== row.bookingIndex)
                                            )
                                          }
                                        />
                                        Select this booking for confirmation
                                      </label>
                                    )}
                                  </section>
                                ))
                            }
                          />
                          {readOnly && acceptedLifecycleDetails(booking.bookingIndex)}
                          {!historicalAfterAcceptance(booking) &&
                            (readOnly ||
                              bookingState?.bookings.some(
                                row => row.bookingIndex === booking.bookingIndex && row.status === 'CONFIRMED'
                              )) &&
                            confirmedEndpointDetails(booking.bookingIndex)}
                          {confirmationEnabled &&
                            lifecycleConfirmationReady &&
                            (partialReview ? selectableBookingIndexes : eligibleBookingIndexes).includes(booking.bookingIndex) &&
                            !readOnly &&
                            !candidateBookings[booking.bookingIndex]?.endingPoint && (
                              <EndpointClarification
                                hasChoices={
                                  semanticReview?.bookings?.[booking.bookingIndex]?.originalFactsV3?.endingPoint?.alternatives?.length > 0
                                }
                                index={booking.bookingIndex}
                                meeting={proposal[booking.bookingIndex]?.meetingPoint}
                                value={clarifications[booking.bookingIndex]}
                                disabled={!!busy.confirm}
                                onChange={value =>
                                  setClarifications(current => {
                                    const next = { ...current };
                                    if (value) next[booking.bookingIndex] = value;
                                    else delete next[booking.bookingIndex];
                                    return next;
                                  })
                                }
                              />
                            )}
                        </fieldset>
                      ))}
                      {partialReview && (
                        <section className="document-booking-progress" aria-label="Booking confirmation progress">
                          {bookingStateLoading && <p role="status">Refreshing booking state…</p>}
                          {bookingStateError && <p role="alert">{bookingStateError}</p>}
                          {reviewMessage && <p role="status">{reviewMessage}</p>}
                          {(bookingStateError || bookingStateLoading) && (
                            <button
                              type="button"
                              disabled={bookingStateLoading || !!busy.confirm}
                              onClick={() => refreshBookingState().catch(() => {})}
                            >
                              Refresh booking state
                            </button>
                          )}
                        </section>
                      )}
                    </>
                  ) : tour ? (
                    proposal.map((booking, bookingIndex) => (
                      <fieldset className="reservation-block" key={bookingIndex}>
                        <legend>Booking {bookingIndex + 1}</legend>
                        {readOnly && <p className="explore-muted">Original document extraction</p>}
                        {semanticReview && <TourBookingDetails review={semanticReview.bookings[bookingIndex]} />}
                        <div className="document-form-grid">
                          {[
                            ['name', 'Activity / tour'],
                            ['bookingReference', 'Booking reference'],
                            ['provider', 'Provider / operator'],
                            ['startDate', 'Start date'],
                            ['startTime', 'Start time'],
                            ['endDate', 'Documented end date'],
                            ['endTime', 'Documented end time'],
                            ['durationMinutes', 'Documented duration (minutes)'],
                            ['timezone', 'Documented timezone'],
                            ['instructions', 'Instructions'],
                          ].map(([key, label]) => (
                            <div key={key}>
                              {label}
                              <br />
                              <span>{displayValue(key, booking[key])}</span>
                            </div>
                          ))}
                          {[
                            ['name', 'Meeting / entry point'],
                            ['address', 'Meeting / entry address'],
                            ['latitude', 'Latitude'],
                            ['longitude', 'Longitude'],
                          ].map(([key, label]) => (
                            <div key={key}>
                              {label}
                              <br />
                              <span>{displayValue(key, booking.meetingPoint?.[key])}</span>
                            </div>
                          ))}
                          <div>
                            Documented ending location
                            <br />
                            <span>
                              {booking.endingPoint
                                ? [booking.endingPoint.name, booking.endingPoint.address].filter(Boolean).join(' — ')
                                : 'Not documented'}
                            </span>
                          </div>
                        </div>
                        {readOnly && confirmedEndpointDetails(bookingIndex)}
                        {!readOnly && (!booking.endingPoint || correctionState.unknownEndpointIndices?.includes(bookingIndex)) && (
                          <EndpointClarification
                            index={bookingIndex}
                            meeting={booking.meetingPoint}
                            value={clarifications[bookingIndex]}
                            disabled={!!busy.confirm}
                            onChange={value =>
                              setClarifications(current => {
                                const next = { ...current };
                                if (value) next[bookingIndex] = value;
                                else delete next[bookingIndex];
                                return next;
                              })
                            }
                          />
                        )}

                        <div>
                          Extracted required arrival
                          <br />
                          <span>
                            {friendlyDateText(arrivalReviews[bookingIndex]?.requiredArrivalLocal) || 'Not established'}{' '}
                            {arrivalReviews[bookingIndex]?.timeZone || ''}
                          </span>
                        </div>
                        {arrivalReviews[bookingIndex]?.issue && <p role="status">{arrivalReviews[bookingIndex].issue}</p>}
                        {!semanticReview && arrivalReviews[bookingIndex]?.candidate && (
                          <p>
                            Calculated arrival candidate: {arrivalReviews[bookingIndex].candidate} {arrivalReviews[bookingIndex].timeZone}.
                            Structured start minus documented lead; source support remains unresolved. Use Correct details and source review
                            to establish it.
                          </p>
                        )}
                        {(!booking.endDate || !booking.endTime) && (
                          <p>
                            {booking.durationMinutes != null
                              ? 'The planned end will be calculated from the documented duration.'
                              : 'Open-ended visit: no complete end date/time or duration was extracted.'}
                          </p>
                        )}
                      </fieldset>
                    ))
                  ) : (
                    proposal.map((group, groupIndex) => (
                      <fieldset className="reservation-block" key={groupIndex}>
                        <legend>Reservation {groupIndex + 1}</legend>
                        <div className="document-form-grid">
                          <div>
                            Confirmation number
                            <br />
                            <span>{displayValue('confirmationNumber', group.confirmationNumber)}</span>
                          </div>
                          <div>
                            Type
                            <br />
                            <span>{displayValue('confirmationNumberType', group.confirmationNumberType)}</span>
                          </div>
                        </div>
                        {group.segments.length === 0 && <p>Segments: Not extracted</p>}
                        {group.segments.map((segment, segmentIndex) => (
                          <div className="segment-block" key={segmentIndex}>
                            <h3>Segment {segmentIndex + 1}</h3>
                            <div className="document-form-grid">
                              {segmentFields.map(([key, label]) => (
                                <div key={key}>
                                  {label}
                                  <br />
                                  <span>{displayValue(key, segment[key])}</span>
                                </div>
                              ))}
                            </div>
                          </div>
                        ))}
                      </fieldset>
                    ))
                  )}
                  {!readOnly && !v3ReadOnly && tour && (
                    <section id="document-booking-corrections" tabIndex={-1}>
                      <TourCorrectionReview
                        key={`${tripId}-${selectedDocumentId}-${reviewExtractionId}-${partialReview ? bookingRevision : 0}`}
                        baseUrl={baseUrl}
                        documentId={selectedDocumentId}
                        extractionId={reviewExtractionId}
                        partialConfirmation={partialReview}
                        acceptedStateToken={bookingState?.acceptedStateToken}
                        effectiveBookings={partialReview ? effectiveBookings : null}
                        mutableBookingIndexes={mutableBookingIndexes}
                        onLifecycleAccepted={lifecycleSaved}
                        onStaleReview={staleBookingState}
                        bookings={proposal}
                        arrivals={arrivalReviews}
                        eligibleBookingIndexes={eligibleBookingIndexes}
                        lifecycleFacts={v3Review ? lifecycleFacts : null}
                        requireEffectivePreview={v3Review}
                        onChange={correctionChanged}
                        disabled={!!busy.confirm || !confirmationEnabled || (partialReview && !bookingReady)}
                        resetAcceptance={resetAcceptance}
                      />
                    </section>
                  )}
                  <CorrectionHistory
                    reviews={correctionHistory.filter(review => review.acceptedAt && review.extractionId === reviewExtractionId)}
                  />

                  {!readOnly && !v3ReadOnly && tour && tripType === 'GROUP' && (
                    <fieldset className="reservation-block">
                      <legend>Participants for these bookings</legend>
                      <p>Select the trip members attending. At least one participant is required.</p>
                      {members.map(member => (
                        <label key={member.id}>
                          <input
                            type="checkbox"
                            checked={participantIds.includes(member.id)}
                            disabled={!!busy.confirm}
                            onChange={event =>
                              setParticipantIds(current =>
                                event.target.checked ? [...current, member.id] : current.filter(id => id !== member.id)
                              )
                            }
                          />
                          {member.user?.name || `Member ${member.id}`}
                        </label>
                      ))}
                    </fieldset>
                  )}
                  {!readOnly && clarificationConflict && (
                    <p role="alert">
                      Remove the user clarification or cancel the endpoint correction for that booking. They cannot both supply the ending
                      location.
                    </p>
                  )}
                  {actionErrors.endpoint && (
                    <p className="status-message error" role="alert">
                      {actionErrors.endpoint}
                    </p>
                  )}
                  {actionErrors.confirm && (
                    <p className="status-message error" role="alert">
                      {actionErrors.confirm}
                    </p>
                  )}
                  {tripDatesProblem && (
                    <TripDatesExtension
                      problem={tripDatesProblem}
                      tripId={tripId}
                      isOwner={members.some(member => member.id === memberId && member.role === 'OWNER')}
                      onExtended={retryConfirm}
                      onTripChanged={onTripChanged}
                    />
                  )}
                </div>
                <footer className="document-review-actions" aria-label="Booking review actions">
                  {!readOnly && !v3ReadOnly && complete && lifecycleConfirmationReady && (
                    <button
                      type="submit"
                      disabled={
                        !confirmationEnabled ||
                        !lifecycleConfirmationReady ||
                        !!busy.confirm ||
                        (partialReview &&
                          (selectedBookingIndexes.length === 0 ||
                            selectedBookingIndexes.some(i => !selectableBookingIndexes.includes(i)))) ||
                        historical ||
                        (tour && (!correctionState.ready || !clarificationsReady || semanticNeedsCorrection)) ||
                        (tour && tripType === 'GROUP' && participantIds.length === 0)
                      }
                    >
                      {busy.confirm ? 'Confirming...' : partialReview ? 'Confirm selected bookings' : 'Confirm & Save'}
                    </button>
                  )}
                  {!readOnly && !v3Review && (
                    <button
                      type="button"
                      disabled={!!busy.confirm || !!busy[`process-${selectedDocumentId}`]}
                      onClick={() => processDocument(selectedDocumentId)}
                    >
                      Reprocess
                    </button>
                  )}
                </footer>
              </form>
            )}
          </div>
        </dialog>
      )}
    </section>
  );
}

export default TravelDocumentsTab;
