import { useEffect, useState } from 'react';
import { readPoll, voteInPoll, closePoll, pickPollWinner, joinPoll } from '../api/pollsApi.js';
import { formatDayTime, formatDayTimeWithZone, formatTime } from '../utils/dateFormat.js';

const CLOSED_LABELS = { ADDED: 'Added', NOT_ADDED: 'Not added', NO_WINNER: 'No winner' };

const placeName = option => option.placeName || 'A place';

function votesText(votes) {
  const count = `${votes.length} ${votes.length === 1 ? 'vote' : 'votes'}`;
  return votes.length ? `${count} (${votes.map(vote => vote.name).join(', ')})` : count;
}

function Choice({ title, time, votes, winner, children }) {
  return <li className={winner ? 'poll-winner' : undefined}>
    <div>
      <strong>{title}</strong>
      {winner && <span className="poll-winner-label">Winner</span>}
      {time && <p className="explore-muted">{time}</p>}
      <p>{votesText(votes)}</p>
    </div>
    <div className="proposal-actions">{children}</div>
  </li>;
}

function outcome(poll) {
  const winner = poll.options.find(option => option.winner);
  if (poll.status === 'ADDED') return `${placeName(winner)} won and was added to the itinerary.`;
  if (poll.status === 'NO_WINNER') return 'No winner';
  return winner ? `${placeName(winner)} won but wasn’t added. ${poll.notAddedReason}` : `Not added. ${poll.notAddedReason}`;
}

function Poll({ poll, busy, anchor, onVote, onClose, onPick }) {
  const open = poll.status === 'OPEN';
  const tied = poll.status === 'TIED';
  const canVote = open && new Date(poll.decideBy) > new Date();
  const mostVotes = Math.max(...poll.options.map(option => option.votes.length));

  function voteButton(label, selected, choice) {
    return <button type="button" disabled={busy} aria-pressed={selected} className={selected ? 'selected' : ''}
      onClick={() => onVote(choice)}>{label}</button>;
  }

  return <li className="poll" id={anchor}>
    <p className="explore-muted">
      Started by {poll.createdByMe ? 'you' : poll.createdBy}
      {open && ` · ${canVote ? 'vote by' : 'voting closed'} ${formatDayTimeWithZone(poll.decideBy)}`}
    </p>
    {poll.note && <p className="poll-note">{poll.note}</p>}
    {tied && <p>It’s a tie. {poll.createdByMe ? 'Pick one of the tied places.' : `Waiting for ${poll.createdBy} to pick.`}</p>}
    {!open && !tied && <p role="status">{outcome(poll)}</p>}
    <ul className="people-list">
      {poll.options.map(option => <Choice key={option.id} title={placeName(option)} votes={option.votes} winner={option.winner}
        time={`${formatDayTime(option.startDateTime)} – ${formatTime(option.endDateTime)}`}>
        {canVote && voteButton('Vote', poll.myOptionId === option.id, { optionId: option.id })}
        {tied && poll.createdByMe && option.votes.length === mostVotes &&
          <button type="button" disabled={busy} onClick={() => onPick(option.id)}>Pick this</button>}
      </Choice>)}
      <Choice title="None of these work" votes={poll.noneVotes}>
        {canVote && voteButton('Vote', poll.voted && poll.myOptionId === null, { none: true })}
      </Choice>
    </ul>
    {open && poll.createdByMe && <button type="button" disabled={busy} onClick={onClose}>Close now</button>}
  </li>;
}

function PastPoll({ poll, busy, onOpen, onJoin, children }) {
  const winner = poll.options.find(option => option.winner);
  // Without a winner there's no place to name, but the day still tells polls apart.
  const { startDateTime } = winner || poll.options[0];
  return <li className="poll past-poll" id={`poll-${poll.id}`}>
    <details onToggle={event => event.currentTarget.open && onOpen()}>
      <summary>
        <span className="people-name">{winner ? placeName(winner) : 'Poll'} · {formatDayTime(startDateTime)}</span>
        <span className="explore-muted">{CLOSED_LABELS[poll.status]}</span>
      </summary>
      <ul className="people-list">{children}</ul>
    </details>
    {poll.canJoin && <button type="button" disabled={busy} onClick={onJoin}>Join</button>}
  </li>;
}

export default function Polls({ tripId, polls, onChanged, onItineraryChanged, showPoll, onPollShown }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [fullResults, setFullResults] = useState({});

  useEffect(() => {
    if (!showPoll) return;
    document.getElementById(`poll-${showPoll}`)?.scrollIntoView();
    onPollShown();
  }, [showPoll, polls]);

  async function loadResults(pollId) {
    setError('');
    try {
      const poll = await readPoll(tripId, pollId);
      setFullResults(current => ({ ...current, [pollId]: poll }));
    } catch (failure) {
      setError(failure.message);
    }
  }

  async function run(action) {
    setBusy(true);
    setError('');
    try {
      const poll = await action();
      if (poll.status === 'ADDED') onItineraryChanged();
    } catch (failure) {
      setError(failure.message);
    }
    // Reload after a failure too, since it usually means the poll has closed since it was loaded.
    await onChanged().catch(failure => setError(failure.message));
    setBusy(false);
  }

  function fullPoll(poll, anchor) {
    return <Poll key={poll.id} poll={poll} busy={busy} anchor={anchor}
      onVote={choice => run(() => voteInPoll(tripId, poll.id, choice))}
      onClose={() => run(() => closePoll(tripId, poll.id))}
      onPick={optionId => run(() => pickPollWinner(tripId, poll.id, optionId))} />;
  }

  if (polls.length === 0) return null;
  // A tied poll still needs a pick, so it stays with the open ones.
  const open = polls.filter(poll => !CLOSED_LABELS[poll.status]);
  const past = polls.filter(poll => CLOSED_LABELS[poll.status]);

  return <div className="document-card">
    <h2>Polls</h2>
    {open.length === 0 ? <p className="explore-muted">No polls are waiting for a vote.</p>
      : <ul className="people-list">{open.map(poll => fullPoll(poll, `poll-${poll.id}`))}</ul>}
    {past.length > 0 && <>
      <h3>Past polls</h3>
      <ul className="people-list">
        {past.map(poll => <PastPoll key={poll.id} poll={poll} busy={busy}
          onOpen={() => loadResults(poll.id)}
          onJoin={() => run(() => joinPoll(tripId, poll.id))}>
          {fullResults[poll.id] ? fullPoll(fullResults[poll.id]) : !error && <li>Loading…</li>}
        </PastPoll>)}
      </ul>
    </>}
    {error && <p className="status-message error" role="alert">{error}</p>}
    {[...polls, ...Object.values(fullResults)].some(poll => poll.options.some(option => option.placeName)) &&
      <p className="explore-attribution">Google Maps</p>}
  </div>;
}
