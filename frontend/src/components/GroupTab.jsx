import { useEffect, useState } from 'react';
import { readMembers, removeMember, leaveTrip, saveMyName, readInvites, sendInvite, cancelInvite } from '../api/membersApi.js';
import { readProposals } from '../api/proposalsApi.js';
import { readPolls } from '../api/pollsApi.js';
import ProposedPlans from './ProposedPlans.jsx';
import Polls from './Polls.jsx';

function initials(name) {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0].toUpperCase()).join('');
}

const AVATAR_COLOURS = [
  ['#dbeafe', '#1e4e8c'], ['#dcfce7', '#17653a'], ['#fef3c7', '#8a5a0b'],
  ['#fce7f3', '#9d2a62'], ['#ede9fe', '#5b3fa0'], ['#ccfbf1', '#115e59'],
];

function Avatar({ user }) {
  const [background, color] = AVATAR_COLOURS[user.id % AVATAR_COLOURS.length];
  return <span className="avatar" style={{ background, color }} aria-hidden="true">
    {initials(user.displayName)}
  </span>;
}

export default function GroupTab({ tripId, actorId, onLeft, onItineraryChanged, reloadKey, showPoll, onPollShown }) {
  const [members, setMembers] = useState([]);
  const [isOwner, setIsOwner] = useState(false);
  const [invites, setInvites] = useState([]);
  const [email, setEmail] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [sent, setSent] = useState('');
  const [inviteError, setInviteError] = useState('');
  const [name, setName] = useState('');
  const [proposals, setProposals] = useState([]);
  const [polls, setPolls] = useState(null);

  async function load() {
    const loaded = await readMembers(tripId);
    const owner = loaded.some(member => member.user.id === actorId && member.role === 'OWNER');
    setMembers(loaded);
    setIsOwner(owner);
    if (loaded.length > 1) {
      setProposals(await readProposals(tripId));
      setPolls(await readPolls(tripId));
    } else if (showPoll) {
      onPollShown();
    }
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
  }, [tripId, reloadKey]);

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

  function remove(member) {
    if (!window.confirm(`Remove ${member.user.displayName} from this trip? They'll be taken off the trip's plans, plans only they were going to will be removed, and so will their proposals and votes.`)) return;
    run(() => removeMember(tripId, member.user.id));
  }

  async function leave() {
    if (!window.confirm("Leave this trip? You'll be taken off the trip's plans, plans only you were going to will be removed, and so will your proposals and votes.")) return;
    setBusy(true);
    setError('');
    try {
      await leaveTrip(tripId);
      onLeft();
    } catch (failure) {
      setError(failure.message);
      setBusy(false);
    }
  }

  async function saveName(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      await saveMyName(name);
      window.location.reload();
    } catch (failure) {
      setError(failure.message);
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

  const me = members.find(member => member.user.id === actorId);

  return <section className="group-tab" aria-label="Group">
    {me?.user.name.includes('@') && <div className="document-card">
      <h2>Add your name</h2>
      <form className="people-invite" onSubmit={saveName}>
        <input aria-label="Your name" placeholder="So others know who you are" value={name}
          onChange={event => setName(event.target.value)} required />
        <button disabled={busy}>Save</button>
      </form>
    </div>}

    <div className="document-card">
      <h2>Who's coming</h2>
      <p className="people-intro">{members.length > 1
        ? `${members.length} people are coming.`
        : "It's just you so far. Invite friends or family to plan this trip together."}</p>
      <ul className="people-list">
        {members.map(member => <li key={member.id}>
          <Avatar user={member.user} />
          <span className="people-name">{member.user.displayName}{member.user.id === actorId && ' (you)'}</span>
          {member.role === 'OWNER' && <span className="explore-muted">Organiser</span>}
          {isOwner && member.role !== 'OWNER' &&
            <button type="button" disabled={busy} onClick={() => remove(member)}>Remove</button>}
          {member.user.id === actorId && member.role !== 'OWNER' &&
            <button type="button" disabled={busy} onClick={leave}>Leave trip</button>}
        </li>)}
      </ul>
    </div>

    {members.length > 1 && polls &&
      <Polls tripId={tripId} polls={polls} onChanged={load} onItineraryChanged={onItineraryChanged}
        showPoll={showPoll} onPollShown={onPollShown} />}

    {members.length > 1 &&
      <ProposedPlans tripId={tripId} proposals={proposals} isOwner={isOwner} onChanged={load} onItineraryChanged={onItineraryChanged} />}

    {isOwner && <>
      <div className="document-card">
        <h2>Invite someone</h2>
        <form className="people-invite" onSubmit={invite}>
          <input type="email" aria-label="Email address" placeholder="friend@example.com" value={email}
            onChange={changeEmail} required />
          <button disabled={busy}>Send invite</button>
        </form>
        {sent && <p className="explore-endpoint-success" role="status">{sent}</p>}
        {inviteError && <p className="status-message error" role="alert">{inviteError}</p>}
      </div>

      <div className="document-card">
        <h2>Waiting to hear back</h2>
        {invites.length === 0 ? <p className="explore-muted">No invites yet.</p> : <ul className="people-list">
          {invites.map(item => <li key={item.id}>
            <span className="people-name">{item.email}</span>
            <span className="explore-muted">{item.status === 'PENDING' ? 'Invited' : 'Declined'}</span>
            {item.status === 'PENDING' &&
              <button type="button" disabled={busy} onClick={() => run(() => cancelInvite(tripId, item.id))}>Cancel invite</button>}
          </li>)}
        </ul>}
      </div>
    </>}
    {error && <p className="status-message error" role="alert">{error}</p>}
  </section>;
}
