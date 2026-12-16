import { useEffect, useState } from 'react';
import {
  INTEREST_CHOICES, COMPANION_CHOICES, BUDGET_CHOICES, budgetWord, loadPreferences, savePreferences, interpretSetupText, words,
  emptyToNull,
} from '../api/recommendationsApi.js';
import { completeSetup } from '../api/membersApi.js';

const DIET_CHOICES = [['none', 'No restrictions'], ['vegetarian', 'Vegetarian'], ['vegan', 'Vegan']];
const STEP_TITLES = ['Who do you usually travel with?', 'What is your budget?', 'What do you enjoy?',
  'What do you like to eat?', 'Anything else we should know?'];
const LAST_STEP = STEP_TITLES.length - 1;
const MAX_TEXT_LENGTH = 500;
const MAX_LIST_ITEMS = 10;

const FIELD_NAMES = {
  interests: 'Enjoys', cuisines: 'Cuisine', avoid: 'Avoid', travelModes: 'Travel by', diet: 'Diet', pace: 'Pace',
  budget: 'Budget', travellingWith: 'Travel with', maxWalkingMinutes: 'Walk up to (minutes)',
};

function proposalChips(proposal) {
  return Object.entries(proposal).filter(([, value]) => value != null).flatMap(([field, value]) => {
    const many = Array.isArray(value);
    const items = many ? value : [value];
    return items.map(item => ({ key: `${field}:${item}`, field, value: item, many, on: true, text: `${FIELD_NAMES[field]}: ${item}` }));
  });
}

function withKept(saved, kept) {
  const next = { ...saved };
  for (const { field, value, many } of kept) {
    if (!many) {
      next[field] = value;
      continue;
    }
    const list = next[field] || [];
    if (list.length < MAX_LIST_ITEMS && !list.includes(value)) next[field] = [...list, value];
  }
  return next;
}

function Chips({ options, chosen, onToggle }) {
  return <div className="chips">
    {options.map(option => {
      const [value, shown] = Array.isArray(option) ? option : [option, option];
      return <button key={value} type="button" className="chip" aria-pressed={chosen.includes(value)}
        onClick={() => onToggle(value)}>{shown}</button>;
    })}
  </div>;
}

function AnythingElse({ saved, onBack, onFinish }) {
  const [text, setText] = useState('');
  const [chips, setChips] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function readText() {
    setBusy(true);
    setError('');
    try {
      setChips(proposalChips(await interpretSetupText(text)));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function keep() {
    setBusy(true);
    setError('');
    try {
      await savePreferences(withKept(saved, chips.filter(chip => chip.on)));
      await onFinish();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }
  const toggle = key => setChips(chips.map(chip => (chip.key === key ? { ...chip, on: !chip.on } : chip)));

  return <>
    <label className="explore-field">In your own words
      <textarea rows="4" maxLength={MAX_TEXT_LENGTH} value={text} disabled={Boolean(chips)}
        onChange={event => setText(event.target.value)} /></label>
    <p className="explore-muted">An AI reads this text to suggest preferences.
      {chips && <> <button type="button" className="link-button" disabled={busy} onClick={() => setChips(null)}>Edit text</button></>}
    </p>
    {chips && (chips.length
      ? <><p>Remove anything that's wrong, then Keep.</p>
        <div className="chips">{chips.map(chip => <button key={chip.key} type="button" className="chip" aria-pressed={chip.on}
          onClick={() => toggle(chip.key)}>{chip.text}</button>)}</div></>
      : <p role="status">Nothing to add.</p>)}
    {error && <p role="alert" className="status-message error">{error}</p>}
    <div className="setup-buttons">
      <button type="button" disabled={busy || Boolean(chips)} onClick={onBack}>Back</button>
      {!chips && <button type="button" disabled={busy || !text.trim()} onClick={readText}>{busy ? 'Reading…' : 'Suggest preferences'}</button>}
      {chips?.length > 0
        ? <button type="button" disabled={busy} onClick={keep}>Keep</button>
        : <button type="button" disabled={busy} onClick={onFinish}>Finish</button>}
    </div>
  </>;
}

export default function SetupQuiz({ onClose }) {
  const [saved, setSaved] = useState(null);
  const [step, setStep] = useState(0);
  const [cuisineText, setCuisineText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [loadError, setLoadError] = useState('');

  useEffect(() => {
    loadPreferences().then(loaded => {
      setSaved(loaded);
      setCuisineText((loaded.cuisines || []).join(', '));
    }, failure => setLoadError(failure.message));
  }, []);

  if (!saved) return <section className="explore-card setup-quiz">
    {loadError
      ? <><p role="alert" className="status-message error">{loadError}</p><button type="button" onClick={onClose}>Close</button></>
      : <p role="status">Loading…</p>}
  </section>;

  const pickOne = (field, value) => setSaved(previous => ({ ...previous, [field]: previous[field] === value ? null : value }));
  const pickMany = (field, value) => setSaved(previous => {
    const current = previous[field] || [];
    return { ...previous, [field]: emptyToNull(current.includes(value) ? current.filter(item => item !== value) : [...current, value]) };
  });

  async function next() {
    setBusy(true);
    setError('');
    try {
      const cuisines = emptyToNull(words(cuisineText));
      setSaved(await savePreferences(step === 3 ? { ...saved, cuisines } : saved));
      setStep(step + 1);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function finish() {
    setBusy(true);
    setError('');
    try {
      await completeSetup();
      onClose();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <section className="explore-card setup-quiz" aria-label="Quick setup">
    <progress value={step + 1} max={STEP_TITLES.length} aria-label={`Step ${step + 1} of ${STEP_TITLES.length}`} />
    <h2>{STEP_TITLES[step]}</h2>
    {step === 0 && <Chips options={COMPANION_CHOICES} chosen={[saved.travellingWith]}
      onToggle={value => pickOne('travellingWith', value)} />}
    {step === 1 && <Chips options={BUDGET_CHOICES} chosen={[budgetWord(saved.budget)]} onToggle={value => pickOne('budget', value)} />}
    {step === 2 && <Chips options={INTEREST_CHOICES} chosen={saved.interests || []} onToggle={value => pickMany('interests', value)} />}
    {step === 3 && <>
      <label className="explore-field">Cuisines (separate with commas)
        <input value={cuisineText} onChange={event => setCuisineText(event.target.value)} /></label>
      <h3>Diet</h3>
      <Chips options={DIET_CHOICES} chosen={[saved.diet]} onToggle={value => pickOne('diet', value)} />
    </>}
    {step === LAST_STEP
      ? <AnythingElse saved={saved} onBack={() => setStep(step - 1)} onFinish={finish} />
      : <div className="setup-buttons">
        <button type="button" disabled={busy || step === 0} onClick={() => setStep(step - 1)}>Back</button>
        <button type="button" disabled={busy} onClick={finish}>Skip</button>
        <button type="button" disabled={busy} onClick={next}>Next</button>
      </div>}
    {error && <p role="alert" className="status-message error">{error}</p>}
  </section>;
}
