import { useState } from 'react';
import NoteField from './NoteField.jsx';

export default function PlanNote({ note, others, onSave }) {
  const [text, setText] = useState(note || '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function save() {
    setBusy(true);
    setError('');
    try {
      await onSave(text);
    } catch (failure) {
      setError(failure.message);
    }
    setBusy(false);
  }

  return <div className="plan-note">
    <NoteField label="Note for the group (type @ to mention someone)" value={text} onChange={setText} members={others} />
    <button type="button" disabled={busy || text.trim() === (note || '')} onClick={save}>Save note</button>
    {error && <p className="status-message error" role="alert">{error}</p>}
  </div>;
}
