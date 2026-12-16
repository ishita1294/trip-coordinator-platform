import { useEffect, useState } from 'react';
import SetupQuiz from './SetupQuiz.jsx';
import {
  INTEREST_CHOICES, TRAVEL_MODE_CHOICES, COMPANION_CHOICES, BUDGET_CHOICES, budgetWord, loadPreferences, savePreferences,
    clearTripPreferences, loadEffectivePreferences, words, emptyToNull,
} from '../api/recommendationsApi.js';

const EMPTY = { interests: [], cuisines: '', diet: '', pace: '', budget: '', maxWalkingMinutes: '', travelModes: [], avoid: '',
  travellingWith: '' };

function toForm(saved) {
  return {
    interests: saved?.interests || [], cuisines: (saved?.cuisines || []).join(', '), diet: saved?.diet || '',
    pace: saved?.pace || '', budget: budgetWord(saved?.budget) || '', maxWalkingMinutes: saved?.maxWalkingMinutes ?? '',
    travelModes: saved?.travelModes || [], avoid: (saved?.avoid || []).join(', '), travellingWith: saved?.travellingWith || '',
  };
}

function hasNothing(saved) {
  return !saved || Object.values(saved).every(value => value == null || value === '' || (Array.isArray(value) && !value.length));
}

function toRequest(form) {
  return {
    interests: emptyToNull(form.interests), cuisines: emptyToNull(words(form.cuisines)), diet: emptyToNull(form.diet),
    pace: emptyToNull(form.pace), budget: emptyToNull(form.budget),
    maxWalkingMinutes: form.maxWalkingMinutes === '' ? null : Number(form.maxWalkingMinutes),
    travelModes: emptyToNull(form.travelModes), avoid: emptyToNull(words(form.avoid)),
    travellingWith: emptyToNull(form.travellingWith),
  };
}

function Choice({ label, value, onChange, options }) {
  return <label className="explore-field">{label}
    <select value={value} onChange={event => onChange(event.target.value)}>
      <option value="">No preference</option>{options.map(option => {
        const [saved, shown] = Array.isArray(option) ? option : [option, option];
        return <option key={saved} value={saved}>{shown}</option>;
      })}
    </select></label>;
}

function Ticks({ legend, options, chosen, onChange }) {
  const toggle = word => onChange(chosen.includes(word) ? chosen.filter(value => value !== word) : [...chosen, word]);
  return <fieldset><legend>{legend}</legend>
    <div className="explore-checks">
      {options.map(word => <label key={word} className="explore-check">
        <input type="checkbox" checked={chosen.includes(word)} onChange={() => toggle(word)} /> {word}</label>)}
    </div>
  </fieldset>;
}

export default function PreferencesPanel({ tripId, onSaved }) {
  const [scope, setScope] = useState('mine');
  const [form, setForm] = useState(EMPTY);
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  // Nothing is loaded until the panel is opened, so Explore makes no extra requests for people who never use it.
  const [opened, setOpened] = useState(false);
  // True while "This trip only" shows the everyday values because the trip has no settings of its own.
  const [usingEveryday, setUsingEveryday] = useState(false);
  const [quizOpen, setQuizOpen] = useState(false);
  const forOneTrip = scope === 'trip';

  useEffect(() => {
    if (!opened || quizOpen) return undefined;
    let current = true;
    setError('');
    setStatus('');
    setUsingEveryday(false);
    loadPreferences(forOneTrip ? tripId : null).then(saved => {
      if (!current) return undefined;
      if (!forOneTrip || !hasNothing(saved)) return setForm(toForm(saved));
      return showEmptyTripOrEveryday(() => current);
    }).catch(failure => current && setError(failure.message));
    return () => { current = false; };
  }, [scope, tripId, opened, quizOpen]);

  /**
   * A trip whose saved set is empty is either one with no settings of its own (show the everyday values) or one saved with every
   * field empty (show it empty, because that is what the search uses). What the search uses tells the two apart.
   */
  async function showEmptyTripOrEveryday(stillCurrent) {
    const used = await loadEffectivePreferences(tripId);
    if (!stillCurrent()) return;
    if (hasNothing(used)) setForm(toForm(used));
    else await showEveryday(stillCurrent);
  }

  async function showEveryday(stillCurrent) {
    const everyday = await loadPreferences(null);
    if (!stillCurrent()) return;
    setForm(toForm(everyday));
    setUsingEveryday(true);
  }

  const set = (field, value) => setForm(previous => ({ ...previous, [field]: value }));

  async function save(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setStatus('');
    try {
      await savePreferences(toRequest(form), forOneTrip ? tripId : null);
      setStatus('Saved. They apply the next time you look for places.');
      setUsingEveryday(false);
      onSaved?.();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function useEverydayPreferences() {
    setBusy(true);
    setError('');
    try {
      await clearTripPreferences(tripId);
      await showEveryday(() => true);
      setStatus('This trip now uses your everyday preferences.');
      onSaved?.();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <details className="explore-card preferences-panel"
    onToggle={event => event.currentTarget.open && setOpened(true)}><summary>Your preferences</summary>
    {quizOpen ? <SetupQuiz onClose={() => {
      setQuizOpen(false);
      onSaved?.();
    }} /> : <form onSubmit={save}>
      {!forOneTrip && <button type="button" className="link-button" onClick={() => setQuizOpen(true)}>
        Answer a few quick questions instead</button>}
      <label className="explore-field">Applies to
        <select value={scope} onChange={event => setScope(event.target.value)}>
          <option value="mine">All my trips</option><option value="trip">This trip only</option></select></label>
      <Ticks legend="Interests" options={INTEREST_CHOICES} chosen={form.interests} onChange={value => set('interests', value)} />
      <label className="explore-field">Cuisines (separate with commas)
        <input value={form.cuisines} onChange={event => set('cuisines', event.target.value)} /></label>
      <Choice label="Diet" value={form.diet} onChange={value => set('diet', value)} options={['vegetarian', 'vegan']} />
      <Choice label="Pace" value={form.pace} onChange={value => set('pace', value)} options={['relaxed', 'balanced', 'packed']} />
      <Choice label="Budget" value={budgetWord(form.budget)} onChange={value => set('budget', value)} options={BUDGET_CHOICES} />
      <label className="explore-field">Most minutes I will walk to a place
        <input type="number" min="1" max="240" value={form.maxWalkingMinutes}
          onChange={event => set('maxWalkingMinutes', event.target.value)} /></label>
      <Ticks legend="Ways I will travel" options={TRAVEL_MODE_CHOICES} chosen={form.travelModes}
        onChange={value => set('travelModes', value)} />
      <label className="explore-field">Things to avoid (separate with commas)
        <input value={form.avoid} onChange={event => set('avoid', event.target.value)} /></label>
      <Choice label={forOneTrip ? 'Travelling with' : 'Usually travel with'} value={form.travellingWith} options={COMPANION_CHOICES}
        onChange={value => set('travellingWith', value)} />
      {forOneTrip && usingEveryday
        && <p role="note">Using your everyday preferences. Change anything and save to make it apply to this trip only.</p>}
      <button disabled={busy}>{busy ? 'Saving…' : 'Save preferences'}</button>
      {forOneTrip && <> <button type="button" disabled={busy} onClick={useEverydayPreferences}>Use my everyday preferences</button></>}
    </form>}
    {status && <p role="status">{status}</p>}
    {error && <p role="alert">{error}</p>}
  </details>;
}
