import { useRef, useState } from 'react';

const NOTE_LIMIT = 500;

export default function NoteField({ label, value, onChange, members }) {
  const [cursor, setCursor] = useState(0);
  const textarea = useRef(null);
  const typed = value.slice(0, cursor).match(/@([^@\n]*)$/);
  const suggestions = typed
    ? members.filter(member => member.user.displayName.toLowerCase().startsWith(typed[1].toLowerCase()))
    : [];

  function change(event) {
    setCursor(event.target.selectionStart);
    onChange(event.target.value);
  }

  function mention(member) {
    const before = `${value.slice(0, typed.index)}@${member.user.displayName} `;
    onChange(before + value.slice(cursor));
    setCursor(before.length);
    textarea.current.focus();
  }

  return <div className="note-field">
    <label>
      {label}
      <textarea ref={textarea} rows={3} maxLength={NOTE_LIMIT} value={value} onChange={change}
        onSelect={event => setCursor(event.target.selectionStart)} />
    </label>
    {suggestions.length > 0 && <ul className="mention-suggestions" aria-label="People to mention">
      {suggestions.map(member => <li key={member.id}>
        <button type="button" onClick={() => mention(member)}>@{member.user.displayName}</button>
      </li>)}
    </ul>}
  </div>;
}
