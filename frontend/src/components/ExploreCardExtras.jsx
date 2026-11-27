import { useState } from 'react';
import { NOT_FOR_ME_REASONS, sendFeedback } from '../api/recommendationsApi.js';

/**
 * The sentences under "Why it suits you". When the AI ranked the places it gives its own one-sentence reason, which is
 * shown instead of the plain rule text; without it the text comes from the interests the server matched, unless the AI wrote the sentences
 * for the list and had
 * nothing to say about this place: then there is no line at all. The diet check is not part of this sentence: it is a
 * short tag (see checkLine).
 */
export function whySentences(fit) {
  const lines = [];
  if (fit?.aiNote) lines.push(fit.aiNote);
  else if (fit?.aiChoseSentence) { /* the AI had nothing worth saying: show no line rather than the rule text */ }
  else if (fit?.matchedInterests?.length) lines.push(`Matches your interest in ${fit.matchedInterests.join(' and ')}.`);
  return lines;
}

export function checkLine(fit) {
  return fit?.dietNote || '';
}

/**
 * The extras under a recommendation card: why it suits the traveller, "Add to itinerary" (which opens the plan below
 * with this place selected) and "Not for me" with an optional reason (the place is hidden for this trip).
 */
export default function ExploreCardExtras({ tripId, placeId, fit, canAdd, onHidden }) {
  const [asking, setAsking] = useState(false);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const why = whySentences(fit);
  const check = checkLine(fit);

  async function hide() {
    setError('');
    try {
      await sendFeedback(tripId, { placeId, action: 'dismissed', reason });
      onHidden(placeId);
    } catch (failure) {
      setError(failure.message);
    }
  }

  return <div className="explore-card-extras">
    {check && <p className="explore-checks">{check}</p>}
    {why.length > 0 && <p className="explore-why"><strong>Why it suits you:</strong> {why.join(' ')}</p>}
    {canAdd && <button type="button" onClick={() => window.dispatchEvent(new CustomEvent('explore-plan-add', { detail: { placeId } }))}>
      Add to itinerary</button>}{' '}
    {asking ? <span>
      <select aria-label="Reason" value={reason} onChange={event => setReason(event.target.value)}>
        {NOT_FOR_ME_REASONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select>{' '}
      <button type="button" onClick={hide}>Hide this place</button>{' '}
      <button type="button" onClick={() => setAsking(false)}>Cancel</button></span>
      : <button type="button" onClick={() => setAsking(true)}>Not for me</button>}
    {error && <p role="alert">{error}</p>}
  </div>;
}
