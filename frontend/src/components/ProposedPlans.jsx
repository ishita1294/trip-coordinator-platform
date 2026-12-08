import { useEffect, useState } from 'react';
import { proposePlan, voteOnProposal, withdrawProposal, agreeProposal, declineProposal } from '../api/proposalsApi.js';
import { loadSuggestedZone } from '../api/itineraryApi.js';
import { formatDay, formatDayTime, formatTime } from '../utils/dateFormat.js';
import { isValidZone } from '../utils/timeZones.js';

const DECIDED_LABELS = { AGREED: 'Agreed', DECLINED: 'Not going ahead' };
const EMPTY_DRAFT = { title: '', day: '', start: '', end: '', timeZone: '', decideBy: '' };

export default function ProposedPlans({ tripId, proposals, isOwner, onChanged, onItineraryChanged }) {
  const [draft, setDraft] = useState(EMPTY_DRAFT);
  const [drafting, setDrafting] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    loadSuggestedZone(tripId).then(zone => setDraft(current => current.timeZone ? current : { ...current, timeZone: zone }));
  }, [tripId]);

  async function run(action) {
    setBusy(true);
    setError('');
    try {
      await action();
      await onChanged();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function changeDraft(field) {
    return event => setDraft({ ...draft, [field]: event.target.value });
  }

  function cancelDraft() {
    setDraft({ ...EMPTY_DRAFT, timeZone: draft.timeZone });
    setError('');
    setDrafting(false);
  }

  async function propose(event) {
    event.preventDefault();
    setError('');
    if (draft.end <= draft.start) {
      setError('The end time has to be after the start time.');
      return;
    }
    if (!isValidZone(draft.timeZone)) {
      setError('Time zone must be a zone name in the form Area/City.');
      return;
    }
    await run(async () => {
      await proposePlan(tripId, {
        title: draft.title,
        startDateTime: `${draft.day}T${draft.start}:00`,
        endDateTime: `${draft.day}T${draft.end}:00`,
        timeZone: draft.timeZone.trim(),
        decideBy: draft.decideBy || null,
      });
      setDraft({ ...EMPTY_DRAFT, timeZone: draft.timeZone });
      setDrafting(false);
    });
  }

  const open = proposals.filter(proposal => proposal.status === 'OPEN');
  const decided = proposals.filter(proposal => proposal.status === 'AGREED' || proposal.status === 'DECLINED');

  return <div className="document-card">
    <div className="proposals-heading">
      <h2>Proposed plans</h2>
      {!drafting && <button type="button" onClick={() => setDrafting(true)}>Propose a plan</button>}
    </div>
    {open.length === 0 ? <p className="explore-muted">No plans are waiting for a vote.</p> : <ul className="people-list">
      {open.map(proposal => <li key={proposal.id} className="proposal">
        <div>
          <strong>{proposal.placeName || proposal.title}</strong>
          {proposal.needsDecision && <span className="proposal-flag">Needs a decision</span>}
          <p className="explore-muted">
            {formatDayTime(proposal.startDateTime)} – {formatTime(proposal.endDateTime)}
            {proposal.decideBy && ` · decide by ${formatDay(proposal.decideBy)}`}
          </p>
          <p className="explore-muted">Proposed by {proposal.proposedByMe ? 'you' : proposal.proposedBy}</p>
          <p>{proposal.yesCount} yes · {proposal.noCount} no
            {proposal.votes.length > 0 && ` (${proposal.votes.map(vote => `${vote.name}: ${vote.vote === 'YES' ? 'yes' : 'no'}`).join(', ')})`}
          </p>
        </div>
        <div className="proposal-actions">
          {!proposal.proposedByMe && ['YES', 'NO'].map(vote =>
            <button key={vote} type="button" disabled={busy} aria-pressed={proposal.myVote === vote}
              className={proposal.myVote === vote ? 'selected' : ''}
              onClick={() => run(() => voteOnProposal(tripId, proposal.id, vote))}>{vote === 'YES' ? 'Yes' : 'No'}</button>)}
          {proposal.proposedByMe &&
            <button type="button" disabled={busy} onClick={() => run(() => withdrawProposal(tripId, proposal.id))}>Withdraw</button>}
          {isOwner && <>
            <button type="button" disabled={busy} onClick={() => run(async () => { await agreeProposal(tripId, proposal.id); onItineraryChanged(); })}>Agree</button>
            <button type="button" disabled={busy} onClick={() => run(() => declineProposal(tripId, proposal.id))}>Not going ahead</button>
          </>}
        </div>
      </li>)}
    </ul>}

    {drafting && <form className="proposal-form" onSubmit={propose}>
      <label className="proposal-what">What <input value={draft.title} maxLength={255} onChange={changeDraft('title')} required /></label>
      <label>Day <input type="date" value={draft.day} onChange={changeDraft('day')} required /></label>
      <label>Starts <input type="time" value={draft.start} onChange={changeDraft('start')} required /></label>
      <label>Ends <input type="time" value={draft.end} onChange={changeDraft('end')} required /></label>
      <label className="proposal-zone">Time zone
        <input value={draft.timeZone} placeholder="e.g. Area/City" autoComplete="off" onChange={changeDraft('timeZone')} required />
      </label>
      <label className="proposal-decide-by">Decide by (optional) <input type="date" value={draft.decideBy} onChange={changeDraft('decideBy')} /></label>
      <div className="proposal-buttons">
        <button disabled={busy}>Propose</button>
        <button type="button" disabled={busy} onClick={cancelDraft}>Cancel</button>
      </div>
    </form>}
    {error && <p className="status-message error" role="alert">{error}</p>}

    {decided.length > 0 && <>
      <h3>Decided</h3>
      <ul className="people-list">
        {decided.map(proposal => <li key={proposal.id}>
          <span className="people-name">{proposal.placeName || proposal.title} · {formatDayTime(proposal.startDateTime)}</span>
          <span className="explore-muted">{DECIDED_LABELS[proposal.status]}</span>
        </li>)}
      </ul>
    </>}
    {proposals.some(proposal => proposal.placeName) && <p className="explore-attribution">Google Maps</p>}
  </div>;
}
