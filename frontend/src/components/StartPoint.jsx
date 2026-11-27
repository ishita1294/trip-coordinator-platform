function sourceNote(shown, placeSelected) {
  if (shown) return shown.source === 'DEVICE' ? 'Device location' : 'Confirmed starting point';
  return placeSelected ? 'Starting place selected' : 'Starting point needs confirmation';
}

function observationTitle(observation, time) {
  if (!observation) return undefined;
  const accuracy = observation.accuracyMeters != null ? ` · accuracy ${Math.round(observation.accuracyMeters)} metres` : '';
  return `${time(observation.observedAt)}${accuracy}`;
}

export default function StartPoint({
  startPoint, shown, placeSelected, selected, rememberedProblem, stale, manualOpen, showPicker, picker,
  time, onOpenPlaces, onReconfirm, onToggleManual,
}) {
  const { observation, originName, explicitOrigin } = startPoint;
  return (
    <>
      <div className="explore-origin-summary">
        <div>
          <strong>{originName ? `Starting from ${originName}.` : 'Starting point not selected'}</strong>
          {rememberedProblem && !explicitOrigin && <small role="status">{rememberedProblem}</small>}
          {/* The bold line already names a chosen place, so the grey note would repeat it. */}
          {(shown || !placeSelected || !originName) && (
            <p className="explore-muted" title={observationTitle(observation, time)}>
              {sourceNote(shown, placeSelected)}
            </p>
          )}
        </div>
        <button type="button" className="explore-origin-action" onClick={onOpenPlaces}>
          {selected ? 'Change starting point' : 'Confirm starting point'}
        </button>
      </div>
      {stale && <p className="explore-notice">The starting point is stale or imprecise. Change or reconfirm it before searching.</p>}
      {stale && observation?.source === 'SELECTED' && (
        <button type="button" onClick={onReconfirm}>
          Reconfirm planned starting point
        </button>
      )}
      <button type="button" onClick={onToggleManual}>
        {manualOpen ? 'Close manual place search' : 'Search by name or address'}
      </button>
      {showPicker && picker}
    </>
  );
}
