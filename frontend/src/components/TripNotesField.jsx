const MOST_NOTE_CHARACTERS = 2000;

export default function TripNotesField({ value, onChange, name }) {
  return <label className="trip-notes-field">What should I keep in mind for this trip?
    <textarea name={name} rows={4} maxLength={MOST_NOTE_CHARACTERS} value={value} onChange={event => onChange(event.target.value)} />
    <span className="trip-notes-count">{value.length} / {MOST_NOTE_CHARACTERS} · Shared with the AI to tailor suggestions</span>
  </label>;
}
