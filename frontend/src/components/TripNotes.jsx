import { useState } from 'react';
import TripNotesField from './TripNotesField.jsx';
import { saveTripNotes } from '../api/recommendationsApi.js';

export default function TripNotes({ trip, onSaved }) {
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState(trip.tripNotes || '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function save(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      await saveTripNotes(trip, text);
      setEditing(false);
      onSaved?.();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function startEditing() {
    setText(trip.tripNotes || '');
    setEditing(true);
  }

  return <section className="trip-notes" aria-label="Trip notes">
    <h2>Trip notes</h2>
    {editing ? <form onSubmit={save}>
      <TripNotesField value={text} onChange={setText} name="tripNotes" />
      <div className="trip-notes-actions">
        <button disabled={busy}>{busy ? 'Saving…' : 'Save notes'}</button>
        <button type="button" disabled={busy} onClick={() => setEditing(false)}>Cancel</button>
      </div>
      {error && <p role="alert">{error}</p>}
    </form> : <>
      <p>{trip.tripNotes || 'No notes yet.'}</p>
      <p className="explore-muted">Shared with the AI to tailor suggestions</p>
      <button type="button" onClick={startEditing}>Edit</button>
    </>}
  </section>;
}
