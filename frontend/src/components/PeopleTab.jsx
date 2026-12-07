import { useEffect, useState } from 'react';
import { readMembers, removeMember, readInvites, sendInvite, cancelInvite } from '../api/membersApi.js';

export default function PeopleTab({ tripId, actorId }) {
  const [members, setMembers] = useState([]);
  const [isOwner, setIsOwner] = useState(false);
  const [invites, setInvites] = useState([]);
  const [email, setEmail] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [sent, setSent] = useState('');
  const [inviteError, setInviteError] = useState('');

  async function load() {
    const loaded = await readMembers(tripId);
    const owner = loaded.some(member => member.user.id === actorId && member.role === 'OWNER');
    setMembers(loaded);
    setIsOwner(owner);
    if (owner) {
      setInvites((await readInvites(tripId)).filter(invite => invite.status === 'PENDING' || invite.status === 'DECLINED'));
    }
  }

  useEffect(() => {
    if (!sent && !inviteError) return;
    const timer = setTimeout(() => { setSent(''); setInviteError(''); }, 4000);
    return () => clearTimeout(timer);
  }, [sent, inviteError]);

  useEffect(() => {
    load().catch(failure => setError(failure.message));
  }, [tripId]);

  async function run(action) {
    setBusy(true);
    setError('');
    try {
      await action();
      await load();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function changeEmail(event) {
    setEmail(event.target.value);
    setSent('');
    setInviteError('');
  }

  async function invite(event) {
    event.preventDefault();
    setBusy(true);
    setSent('');
    setInviteError('');
    try {
      await sendInvite(tripId, email);
      setSent(`Invite sent to ${email.trim()}`);
      setEmail('');
      await load();
    } catch (failure) {
      if (failure.status === 409) setEmail('');
      setInviteError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <section className="trip-notes people-tab" aria-label="People">
    <h2>Members</h2>
    <ul className="people-list">
      {members.map(member => <li key={member.id}>
        <span>{member.user.name}{member.user.id === actorId && ' (you)'}</span>
        <span className="explore-muted">{member.role === 'OWNER' ? 'Owner' : 'Member'}</span>
        {isOwner && member.role !== 'OWNER' &&
          <button type="button" disabled={busy} onClick={() => run(() => removeMember(tripId, member.user.id))}>Remove</button>}
      </li>)}
    </ul>

    {isOwner && <>
      <h2>Invite by email</h2>
      <form className="people-invite" onSubmit={invite}>
        <input type="email" aria-label="Email address" value={email} onChange={changeEmail} required />
        <button disabled={busy}>Send invite</button>
      </form>
      {sent && <p className="explore-endpoint-success" role="status">{sent}</p>}
      {inviteError && <p className="status-message error" role="alert">{inviteError}</p>}

      <h2>Waiting for a reply</h2>
      {invites.length === 0 ? <p className="explore-muted">No invites yet.</p> : <ul className="people-list">
        {invites.map(item => <li key={item.id}>
          <span>{item.email}</span>
          <span className="explore-muted">{item.status === 'PENDING' ? 'Invited' : 'Declined'}</span>
          {item.status === 'PENDING' &&
            <button type="button" disabled={busy} onClick={() => run(() => cancelInvite(tripId, item.id))}>Cancel invite</button>}
        </li>)}
      </ul>}
    </>}
    {error && <p className="status-message error" role="alert">{error}</p>}
  </section>;
}
