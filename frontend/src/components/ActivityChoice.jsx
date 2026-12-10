export const PREFERENCES = {
  CULTURE: 'Museums / Culture',
  FOOD: 'Food / Coffee',
  SHOPPING: 'Shopping',
  OUTDOORS: 'Outdoors',
  SIGHTSEEING: 'Sightseeing',
  RELAXATION: 'Relaxation',
  ENTERTAINMENT: 'Entertainment',
};

// Shared with the Ask AI option buttons.
export function activityLabel(value, openEnded = false) {
  return value === 'ANYTHING' ? (openEnded ? 'Anything worthwhile' : 'Anything that fits') : PREFERENCES[value] || value;
}

const SHOPPING_INTENTS = {
  MALLS: 'Malls',
  LOCAL_MARKETS: 'Local markets',
  FASHION: 'Fashion',
  ELECTRONICS: 'Electronics',
  BOOKS_STATIONERY: 'Books / stationery',
};

function Options({ choices }) {
  return Object.entries(choices).map(([value, label]) => (
    <option key={value} value={value}>
      {label}
    </option>
  ));
}

export default function ActivityChoice({ step, settings, openEnded, onChange }) {
  return (
    <section className="explore-card">
      <h3>{step}. What would you like to do?</h3>
      <label className="explore-field explore-full-width">
        Activity preference <span>Optional</span>
        <select value={settings.preference} onChange={event => onChange({ preference: event.target.value, intent: '' })}>
          <Options choices={{ ANYTHING: activityLabel('ANYTHING', openEnded), ...PREFERENCES }} />
        </select>
      </label>
      {settings.preference === 'SHOPPING' && (
        <label className="explore-field">
          Shopping intent <span>Optional</span>
          <select value={settings.intent} onChange={event => onChange({ intent: event.target.value })}>
            <option value="">All shopping</option>
            <Options choices={SHOPPING_INTENTS} />
          </select>
        </label>
      )}
    </section>
  );
}
