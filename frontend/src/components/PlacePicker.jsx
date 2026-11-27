import { NO_BIAS_HINT } from '../utils/searchBias.js';

function SearchBox({ view, actions }) {
  const { query, endpointDraft, sameMeeting, endpointSaving, loading, busy, hasTraveller, hasBias, purpose } = view;
  const forLocation = endpointDraft || sameMeeting;
  const findLabel = forLocation
    ? loading && !endpointSaving ? 'Finding location…' : 'Find location'
    : purpose === 'ENDPOINT' ? 'Find activity ending place' : 'Find starting place';
  return (
    <>
      <label className="explore-field">
        {endpointDraft ? 'Where does this activity end?' : sameMeeting ? 'Meeting location name or address' : 'Place name or address'}
        <input
          value={query}
          placeholder={endpointDraft ? 'Enter place name or address' : undefined}
          disabled={endpointSaving}
          maxLength={160}
          onChange={event => actions.changeQuery(event.target.value)}
          onKeyDown={event => {
            if (event.key === 'Enter') {
              event.preventDefault();
              if (query.trim().length >= 2) actions.find();
            }
          }}
        />
      </label>
      {!hasBias && <small className="explore-muted">{NO_BIAS_HINT}</small>}
      <button
        type="button"
        onClick={actions.find}
        disabled={busy || !hasTraveller || query.trim().length < 2 || loading || endpointSaving}
      >
        {findLabel}
      </button>
    </>
  );
}

function emptyChoiceLabel(view) {
  const { loading, choices, status, purpose, pickerChoice } = view;
  const ending = purpose === 'ENDPOINT';
  if (loading) return ending ? 'Loading activity ending places…' : 'Loading starting places…';
  if (choices.length) {
    if (!ending) return 'Choose your starting place';
    return pickerChoice === 'SAME_AS_MEETING_POINT' ? 'Select the matching meeting location' : 'Select the activity ending place';
  }
  if (status) return 'No selectable places — see the message above';
  return ending ? 'No activity ending place yet' : 'No starting place yet — choose one below';
}

function Attribution({ choices, attribution }) {
  return (
    <>
      <p className="explore-google" translate="no">
        Google Maps
      </p>
      <p className="explore-attribution">{attribution(choices.flatMap(place => place.attributions || []))}</p>
    </>
  );
}

function PlaceChoices({ view, actions }) {
  const { choices, selection, loading, busy, endpointSaving, endpointDraft, purpose } = view;
  const label = endpointDraft ? 'Matching locations' : purpose === 'ENDPOINT' ? 'Activity ending place' : 'Starting place';
  const openPlaces = () => {
    if (purpose !== 'ENDPOINT') actions.openPlaces();
  };
  return (
    <label className="explore-field">
      {label}
      <select
        value={selection}
        disabled={busy || loading || endpointSaving}
        onFocus={openPlaces}
        onPointerDown={openPlaces}
        onChange={event => actions.choose(event.target.value)}
      >
        <option value="">{emptyChoiceLabel(view)}</option>
        {choices.map(place => (
          <option key={place.id} value={place.id}>
            {place.name} — {place.address}
          </option>
        ))}
      </select>
    </label>
  );
}

function PlaceList({ view, actions }) {
  const { endpointDraft, purpose, deviceLocation, busy, locating, hasTraveller, status, loading, choices, manualOpen } = view;
  return (
    <>
      {endpointDraft && <SearchBox view={view} actions={actions} />}
      {purpose !== 'ENDPOINT' && (
        <button type="button" onClick={actions.locate} disabled={busy || locating}>
          {locating ? 'Getting your location…' : deviceLocation ? 'Refresh my current location' : 'Use my current location'}
        </button>
      )}
      {!hasTraveller && <p role="status">Select a traveler from this trip before searching for a starting place.</p>}
      {status && <p role="status">{status}</p>}
      {((!endpointDraft && loading) || choices.length > 0) && <PlaceChoices view={view} actions={actions} />}
      {choices.some(place => place.id !== 'current-starting-point') && <Attribution choices={choices} attribution={view.attribution} />}
      {!endpointDraft && purpose === 'ENDPOINT' && (
        <button type="button" onClick={actions.toggleManual}>
          {manualOpen ? 'Close manual place search' : 'Search by name or address'}
        </button>
      )}
      {!endpointDraft && manualOpen && <SearchBox view={view} actions={actions} />}
    </>
  );
}

function MeetingMatches({ view, actions }) {
  const { status, choices, busy, loading, endpointSaving, manualOpen } = view;
  return (
    <div aria-label="Matching booking meeting locations">
      {status && <p role="status">{status}</p>}
      {choices.length > 0 && (
        <>
          <p className="explore-muted">Confirm the actual meeting/entry point. A venue listing may not identify a named entrance.</p>
          <ul>
            {choices.map(place => (
              <li key={place.id}>
                <strong>{place.name}</strong>
                {place.address && <p>{place.address}</p>}
                <button
                  type="button"
                  disabled={busy || loading || endpointSaving}
                  onClick={() => actions.confirmMeeting(place)}
                >
                  Confirm {place.name}
                </button>
              </li>
            ))}
          </ul>
          <Attribution choices={choices} attribution={view.attribution} />
        </>
      )}
      {manualOpen ? (
        <SearchBox view={view} actions={actions} />
      ) : (
        <button type="button" disabled={busy || loading || endpointSaving} onClick={actions.searchAnother}>
          Search for another match
        </button>
      )}
    </div>
  );
}

export default function PlacePicker({ meeting, view, actions }) {
  return meeting ? <MeetingMatches view={view} actions={actions} /> : <PlaceList view={view} actions={actions} />;
}
