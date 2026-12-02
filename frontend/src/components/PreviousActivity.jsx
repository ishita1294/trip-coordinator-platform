import { usePlaceNames } from '../hooks/usePlaceNames.js';
import { PREVIOUS, stopPlace, stopTitle } from '../utils/stopNames.js';

const CHOICES = [
  ['UNKNOWN', () => 'I do not know yet'],
  ['SAME_AS_MEETING_POINT', endpoint => endpoint.sameAsMeetingLabel],
  ['LOCATION', () => 'Somewhere else'],
];

function endsAtText(endpoint, shown) {
  if (!endpoint.confirmed) return 'Not confirmed';
  const { evidence, endingName, sameMeeting } = endpoint;
  const name = sameMeeting
    ? evidence.name || evidence.address || endingName
    : endingName || evidence.name || evidence.address;
  return shown(name) || 'Confirmed endpoint';
}

function resolveLabel(endpoint) {
  if (!endpoint.sameMeeting) return 'Resolve activity ending location';
  if (!endpoint.evidence.placeId) return 'Find matching meeting locations';
  return endpoint.state === 'RESOLUTION_FAILED' ? 'Retry saved meeting location' : 'Change map match';
}

function ChoiceOptions({ endpoint, busy, actions }) {
  const { draft, choice: saved, saving } = endpoint;
  return (
    <fieldset className="explore-endpoint-options">
      <legend>Where does this activity end?</legend>
      {CHOICES.map(([choice, label]) => (
        <label key={choice}>
          <input
            type="radio"
            name="activity-ending-location"
            value={choice}
            checked={(draft || saved) === choice}
            disabled={busy || saving}
            onChange={() => actions.changeChoice(choice)}
            onClick={() => {
              if (saved === choice && choice === 'LOCATION' && !draft) actions.changeChoice(choice);
            }}
          />
          {label(endpoint)}
        </label>
      ))}
    </fieldset>
  );
}

function DraftButtons({ endpoint, busy, loading, canConfirm, actions }) {
  const { saving, choiceStatus } = endpoint;
  const blocked = busy || loading || saving || choiceStatus === 'LOADING' || choiceStatus === 'ERROR' || !canConfirm;
  return (
    <>
      <button type="button" disabled={blocked} onClick={actions.confirmDraft}>
        {saving ? 'Saving ending location…' : 'Confirm ending location'}
      </button>
      <button type="button" disabled={saving} onClick={actions.cancel}>
        Cancel
      </button>
    </>
  );
}

export default function PreviousActivity({ window, endsAt, endpoint, busy, loading, canConfirm, picker, actions }) {
  const { names } = usePlaceNames();
  const { draft, feedback, choiceStatus, ready, confirmed, sameMeeting, sameMeetingPicker, identityKnown, notReady } = endpoint;
  const showResolve = !draft && !sameMeetingPicker && confirmed && !ready;
  return (
    <section className="explore-card" aria-label="Previous activity">
      <h3>Previous activity</h3>
      <p>
        <strong>{stopTitle(window.before, names, PREVIOUS)}</strong> · Ends {endsAt}
      </p>
      <p className="explore-muted">Where this activity finishes. The original booking stays in Travel Documents.</p>
      <p>Activity ends at: {endsAtText(endpoint, name => stopPlace(name, window.before.itineraryItemId, names))}</p>
      <ChoiceOptions endpoint={endpoint} busy={busy} actions={actions} />
      {showResolve && (
        <button
          className="explore-origin-action"
          type="button"
          disabled={busy || loading || choiceStatus !== 'READY'}
          onClick={actions.resolve}
        >
          {resolveLabel(endpoint)}
        </button>
      )}
      {choiceStatus === 'LOADING' && <p role="status">Loading the saved ending-location choice…</p>}
      {!draft && ready && sameMeeting && <p className="explore-muted">Meeting place found on the map.</p>}
      {!draft && (notReady || (identityKnown && !ready)) && <p role="status">{endpoint.requirement}</p>}
      {picker}
      {draft && <DraftButtons endpoint={endpoint} busy={busy} loading={loading} canConfirm={canConfirm} actions={actions} />}
      {feedback && (
        <p className={feedback.error ? 'status-message error' : 'explore-endpoint-success'} role={feedback.error ? 'alert' : 'status'}>
          {feedback.message}
        </p>
      )}
    </section>
  );
}
