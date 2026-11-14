import { useState } from 'react';
import { formatDay, formatTime, formatDayTime } from '../utils/dateFormat.js';
import { conflictTypeLabel, formatScheduleDateTime as formatDateTime } from '../utils/itineraryFormatting.js';
import { bookingFacts, cleanTitle, isManualItem } from '../utils/itineraryDays.js';

/** One "label: value" row of the detail list; it is left out entirely when the booking gave no value. */
function Fact({ label, value }) {
  if (!value) return null;
  return (
    <div>
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

/** "Thu 12 Nov, 6:00 – 8:00 AM" (or "Thu 12 Nov, 6:00 AM" when no end is planned; both days when it runs overnight). */
function whenText(item) {
  const start = formatDayTime(item.startDateTime);
  if (!item.endDateTime) return `${start} · end not planned`;
  const sameDay = formatDay(item.startDateTime) === formatDay(item.endDateTime);
  return sameDay ? `${start} – ${formatTime(item.endDateTime)}` : `${start} – ${formatDayTime(item.endDateTime)}`;
}

/** "Thu 12 Nov, 11:00 – 11:30 AM": the new time of a suggestion, sharing the AM/PM when both ends have the same one. */
function suggestedTimeText(start, end) {
  if (formatDay(start) !== formatDay(end)) return `${formatDayTime(start)} – ${formatDayTime(end)}`;
  const from = formatTime(start);
  const to = formatTime(end);
  const sharedHalfDay = from.slice(-2) === to.slice(-2);
  return `${formatDay(start)}, ${sharedHalfDay ? from.slice(0, -3) : from} – ${to}`;
}

/**
 * What a suggestion does, in plain words. If the suggestion moves this item we say "Move after the tour" (the tour being
 * the other item); if it moves the other item we say "Move the tour after this item". Later start means "after".
 */
function moveWording(suggestion, item, otherTitle) {
  const movesThisItem = suggestion.itemId === item.id;
  const later = suggestion.proposedStartDateTime > item.startDateTime;
  if (movesThisItem) return `Move ${later ? 'after' : 'before'} ${otherTitle}`;
  return `Move ${otherTitle} ${later ? 'after' : 'before'} this item`;
}

/**
 * The "choose, then confirm" list of suggested new times for one clash. The traveller picks one option (nothing is
 * changed yet) and then presses "Use this time", which applies only the picked option. Real radio buttons keep it
 * usable with the keyboard and screen readers.
 */
function SuggestedResolutions({ conflict, item, otherTitle, suggestions, applying, onApply }) {
  const [pickedIndex, setPickedIndex] = useState(null);
  const headingId = `resolutions-heading-${conflict.id}`;
  // The server says once what to check (for example venue availability and travel time); we show it once, not per option.
  const checkNote = suggestions.find(suggestion => suggestion.verificationRequired)?.verificationReason
    || (suggestions.some(suggestion => suggestion.verificationRequired) && 'Please check venue availability and travel time.');
  return (
    <div className="resolution-suggestions">
      <h4 id={headingId}>Suggested resolutions</h4>
      {checkNote && <p className="resolution-note">{checkNote}</p>}
      <div role="radiogroup" aria-labelledby={headingId}>
        {suggestions.map((suggestion, index) => (
          <label key={`${suggestion.itemId}-${index}`} className="resolution-option">
            <input type="radio" name={`resolution-${conflict.id}`} checked={pickedIndex === index}
                   onChange={() => setPickedIndex(index)} />
            <span>
              <strong>{moveWording(suggestion, item, otherTitle)}</strong>
              <br />
              {suggestedTimeText(suggestion.proposedStartDateTime, suggestion.proposedEndDateTime)}
            </span>
          </label>
        ))}
      </div>
      <button type="button" disabled={pickedIndex === null || applying} onClick={() => onApply(conflict.id, suggestions[pickedIndex])}>
        Use this time
      </button>
    </div>
  );
}

/**
 * The pop-up for one itinerary item, kept to the essentials: when it is, when to be there, where to meet, where it
 * ends, the booking reference and provider. Booking items offer "Ask about this booking" and "View original document";
 * items added by hand offer Edit and Remove. If the item clashes with another, the clash and its suggested fixes follow.
 */
function ItineraryDetailModal({ item,
                                conflicts,
                                resolutionSuggestions,
                                visibleSuggestionConflictId,
                                suggestionLoadingId,
                                applyLoadingId,
                                suggestionErrors,
                                applyErrors,
                                onSuggestResolutions,
                                onApplyResolution,
                                onAskAboutBooking,
                                onViewOriginalDocument,
                                onEdit,
                                onRemove,
                                onClose }) {
  const facts = bookingFacts(item);
  const manual = isManualItem(item);
  return (
    <div className="modal-backdrop" role="presentation" onClick={onClose}>
      <section
        className="detail-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="detail-title"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="modal-header">
          <p className="eyebrow">Itinerary Detail</p>
          <button
            type="button"
            className="close-button"
            onClick={onClose}
            aria-label="Close itinerary detail"
          >
            x
          </button>
        </div>

        <h2 id="detail-title">{cleanTitle(item.title)}</h2>
        <dl className="detail-list">
          <Fact label="When" value={whenText(item)} />
          {facts?.arrivalTime && <Fact label={facts.arrivalLabel} value={facts.arrivalTime} />}
          <Fact label="Meeting point" value={facts?.meetingPoint} />
          <Fact label="Drop-off" value={facts?.dropOff} />
          <Fact label="Booking reference" value={facts?.reference} />
          <Fact label="Provider" value={facts?.provider} />
        </dl>

        <div className="detail-actions">
          {facts && onAskAboutBooking && (
            <button type="button" onClick={() => onAskAboutBooking(item)}>Ask about this booking</button>
          )}
          {facts && onViewOriginalDocument && (
            <button type="button" onClick={() => onViewOriginalDocument(item)}>View original document</button>
          )}
          {manual && onEdit && <button type="button" onClick={() => onEdit(item)}>Edit</button>}
          {manual && onRemove && <button type="button" onClick={() => onRemove(item)}>Remove</button>}
        </div>

        {conflicts.length > 0 && (
          <div className="modal-conflicts">
            <h3>Conflicts with</h3>
            {conflicts.map(conflict => {
              const otherTitle = (conflict.firstItemId === item.id ? conflict.secondItemTitle : conflict.firstItemTitle) || 'Untitled item';
              const suggestions = resolutionSuggestions[conflict.id] || [];
              // Once the suggestions are on screen the "Suggest resolutions" button has done its job, so it goes away.
              const showingSuggestions = visibleSuggestionConflictId === conflict.id && suggestions.length > 0;
              return (
                <div key={conflict.id} className="conflict-detail">
                  <p>{otherTitle} ({conflictTypeLabel(conflict.type)})</p>
                  {!showingSuggestions && (
                    <button type="button" onClick={() => onSuggestResolutions(conflict.id)} disabled={suggestionLoadingId === conflict.id}>
                      {suggestionLoadingId === conflict.id ? 'Generating suggestions...' : 'Suggest resolutions'}
                    </button>
                  )}
                  {showingSuggestions && (
                    <SuggestedResolutions conflict={conflict} item={item} otherTitle={otherTitle} suggestions={suggestions}
                                          applying={applyLoadingId === conflict.id} onApply={onApplyResolution} />
                  )}
                  {suggestionErrors?.[conflict.id] && <p className="status-message error">{suggestionErrors[conflict.id]}</p>}
                  {applyErrors?.[conflict.id] && <p className="status-message error">{applyErrors[conflict.id]}</p>}
                </div>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
}

export default ItineraryDetailModal;
