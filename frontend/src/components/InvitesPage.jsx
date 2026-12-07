import { useState } from 'react';
import { acceptInvite, declineInvite } from '../api/membersApi.js';
import { formatDayTime } from '../utils/dateFormat.js';

export default function InvitesPage({ invites, onAccepted, onChanged, onClose }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function respond(action) {
    setBusy(true);
    setError('');
    try {
      await action();
    } catch (failure) {
      setError(failure.message);
      onChanged();
    } finally {
      setBusy(false);
    }
  }

  function accept(invite) {
    return respond(async () => {
      await acceptInvite(invite.id);
      onAccepted(invite);
    });
  }

  function decline(invite) {
    return respond(async () => {
      await declineInvite(invite.id);
      onChanged();
    });
  }

  return <section className="trip-notes people-tab" aria-label="Trip invites">
    <h2>Trip invites</h2>
    {invites.length === 0 ? <p className="explore-muted">You have no trip invites.</p> : <ul className="people-list">
      {invites.map(invite => <li key={invite.id}>
        <span>{invite.tripName}
          <span className="explore-muted"> · invited by {invite.invitedBy} on {formatDayTime(invite.createdAt)}</span></span>
        <button type="button" disabled={busy} onClick={() => accept(invite)}>Accept</button>
        <button type="button" disabled={busy} onClick={() => decline(invite)}>Decline</button>
      </li>)}
    </ul>}
    {error && <p className="status-message error" role="alert">{error}</p>}
    <button type="button" onClick={onClose}>Back</button>
  </section>;
}
