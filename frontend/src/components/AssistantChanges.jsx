import { useEffect, useState } from 'react';
import * as api from '../api/assistantApi.js';
import { formatDay, formatTime } from '../utils/dateFormat.js';
import { cleanTitle } from '../utils/itineraryDays.js';
import { usePlaceNames } from '../hooks/usePlaceNames.js';

const when = change => `${formatDay(change.startAt)}, ${formatTime(change.startAt)}–${formatTime(change.endAt)}`;

function Change({ change: initial, conversationId, planName, placeName, onPlanAdded, onPlanChanged }) {
  const [change, setChange] = useState(initial);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const text = {
    MOVE: `Move ${planName(change.itemId)} to ${when(change)}`,
    REMOVE: `Remove ${planName(change.itemId)}`,
    ADD_PLACE: `Add ${placeName(change.placeId)} on ${when(change)}`,
  }[change.kind];

  async function answer(confirm) {
    setBusy(true); setError('');
    try {
      if (confirm) {
        setChange(await api.confirmChange(conversationId, change.id));
        if (change.kind === 'ADD_PLACE') onPlanAdded?.();
        else onPlanChanged?.();
      } else {
        setChange(await api.skipChange(conversationId, change.id));
      }
    } catch (failure) {
      setError(failure.message);
    } finally { setBusy(false); }
  }

  return <li className="assistant-place">
    <strong>{text}</strong>
    {change.status === 'DONE' && <span>Done</span>}
    {change.status === 'SKIPPED' && <span>Skipped</span>}
    {change.status === 'PENDING' && <span className="assistant-change-actions">
      <button type="button" disabled={busy} onClick={() => answer(true)}>Confirm</button>
      <button type="button" disabled={busy} onClick={() => answer(false)}>Skip</button></span>}
    {error && <span role="alert">{error}</span>}
  </li>;
}

export default function AssistantChanges({ changes, conversationId, placeName, onPlanAdded, onPlanChanged }) {
  const { names } = usePlaceNames();
  const [titles, setTitles] = useState({});

  // Loaded once, so a plan the traveller just removed still shows its name on its card.
  useEffect(() => {
    const tripIds = new Set(changes.filter(change => change.kind !== 'ADD_PLACE').map(change => change.tripId));
    tripIds.forEach(tripId => api.readItems(tripId).then(items => {
      setTitles(before => ({ ...before, ...Object.fromEntries(items.map(item => [item.id, cleanTitle(item.title)])) }));
    }).catch(() => {}));
  }, []);

  return <section className="assistant-places" aria-label="Suggested changes">
    <p className="assistant-places-label">Suggested changes</p>
    <ul>{changes.map(change => <Change key={change.id} change={change} conversationId={conversationId}
      planName={itemId => names[itemId] || titles[itemId] || 'this plan'} placeName={placeName} onPlanAdded={onPlanAdded} onPlanChanged={onPlanChanged} />)}</ul>
  </section>;
}
