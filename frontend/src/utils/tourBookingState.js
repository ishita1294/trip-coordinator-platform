const statuses=new Set(['CONFIRMED','CONFIRMED_RESERVATION_DELETED','PENDING_ACTIVE','PENDING_REVIEW','HISTORICAL']);
const dispositions=new Set(['ACTIVE_ELIGIBLE','REQUIRES_REVIEW','HISTORICAL']);
const states=new Set(['ACTIVE','CANCELLED','SUPERSEDED','PROVISIONAL','UNKNOWN']);
const positive=value=>Number.isSafeInteger(value) && value>0;
export function validateBookingState(value,documentId,extractionId,indexes){
  if(value?.documentId!==documentId || value.extractionId!==extractionId
    || !/^[a-f0-9]{64}$/.test(value.extractionSha256 || '') || !/^[a-f0-9]{64}$/.test(value.acceptedStateToken || '')
    || !['REVIEW_REQUIRED','PROCESSED'].includes(value.documentStatus) || !Array.isArray(value.acceptedReviews)
    || value.acceptedReviews.some(r=>!positive(r.reviewId) || !Number.isSafeInteger(r.version) || r.version<1)
    || !Array.isArray(value.bookings) || value.bookings.length!==indexes.length)
    throw new Error('Booking state is unavailable or belongs to another extraction. Close and reopen the document before confirming.');
  const seen=new Set();
  for(const row of value.bookings){
    if(!indexes.includes(row?.bookingIndex) || seen.has(row.bookingIndex) || !statuses.has(row.status)
      || row.eligibility?.bookingIndex!==row.bookingIndex || !dispositions.has(row.eligibility.disposition)
      || !states.has(row.eligibility.lifecycleState) || !row.originalLifecycle || !row.effectiveBooking
      || row.status==='PENDING_ACTIVE' && row.eligibility.disposition!=='ACTIVE_ELIGIBLE'
      || row.status==='PENDING_REVIEW' && row.eligibility.disposition!=='REQUIRES_REVIEW'
      || row.status==='HISTORICAL' && row.eligibility.disposition!=='HISTORICAL'
      || row.status.startsWith('CONFIRMED') && (!positive(row.receiptId) || !positive(row.historicalReservationId)))
      throw new Error('The booking-state response is incomplete or inconsistent. Reload the current extraction.');
    seen.add(row.bookingIndex);
  }
  return value;
}
export function canSelectBooking(row,preview=null){
  if(!row || !['PENDING_ACTIVE','PENDING_REVIEW'].includes(row.status))return false;
  if(preview)return preview.bookingIndex===row.bookingIndex && preview.confirmationEligible===true && preview.eligibility?.disposition==='ACTIVE_ELIGIBLE';
  return row.status==='PENDING_ACTIVE' && row.eligibility.disposition==='ACTIVE_ELIGIBLE' && !row.schedulingBlockCode;
}
export const bookingStatusLabels={
  CONFIRMED:'Confirmed — reservation exists',CONFIRMED_RESERVATION_DELETED:'Previously confirmed — reservation deleted; cannot be reconfirmed',
  PENDING_ACTIVE:'Active — awaiting explicit confirmation',PENDING_REVIEW:'Provisional or unresolved — clarification required',HISTORICAL:'Historical — no actionable booking',
};

const schedulingMessages={
  TEMPORAL_CONSTRAINT_NOT_REPRESENTABLE:'The timing rules in this booking (for example a conditional, approximate or windowed time) cannot be saved exactly as written, so it cannot be confirmed yet. Check the times against the document.',
  SEMANTIC_FACT_UNRESOLVED:'Some details of this booking are unclear in the document. Correct them before confirming.',
};
/** Plain-language reason a booking cannot be confirmed yet; an unknown code gets a general sentence, never the raw code. */
export function schedulingBlockMessage(code){
  return schedulingMessages[code] || 'The schedule of this booking needs your review before it can be confirmed.';
}
