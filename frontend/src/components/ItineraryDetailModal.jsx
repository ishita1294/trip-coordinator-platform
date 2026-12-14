import { useState } from 'react';
import { formatDay, formatTime, formatDayTime } from '../utils/dateFormat.js';
import { conflictTypeLabel, formatScheduleDateTime as formatDateTime } from '../utils/itineraryFormatting.js';
import PlaceTitle from './PlaceTitle.jsx';
import PlanNote from './PlanNote.jsx';
import { bookingFacts, isManualItem } from '../utils/itineraryDays.js';

function Fact({ label, value }) {
  if (!value) return null;
  return (
    <div>
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function whenText(item) {
  const start = formatDayTime(item.startDateTime);
  if (!item.endDateTime) return `${start} · end not planned`;
  const sameDay = formatDay(item.startDateTime) === formatDay(item.endDateTime);
  return sameDay ? `${start} – ${formatTime(item.endDateTime)}` : `${start} – ${formatDayTime(item.endDateTime)}`;
}

function suggestedTimeText(start, end) {
  if (formatDay(start) !== formatDay(end)) return `${formatDayTime(start)} – ${formatDayTime(end)}`;
  return `${formatDay(start)}, ${formatTime(start)} – ${formatTime(end)}`;
}

function moveWording(suggestion, item, otherTitle) {
  const movesThisItem = suggestion.itemId === item.id;
  const later = suggestion.proposedStartDateTime > item.startDateTime;
  if (movesThisItem) return `Move ${later ? 'after' : 'before'} ${otherTitle}`;
  return `Move ${otherTitle} ${later ? 'after' : 'before'} this item`;
}

function SuggestedResolutions({ conflict, item, otherTitle, suggestions, applying, onApply }) {
  const [pickedIndex, setPickedIndex] = useState(null);
  const headingId = `resolutions-heading-${conflict.id}`;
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

function ItineraryDetailModal({ item,
                                placeName,
                                placeNames = {},
                                namesLoading,
                                attribution,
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
                                isGroup,
                                isGoing,
                                canChange,
                                members,
                                currentMemberId,
                                onSaveNote,
                                membershipError,
                                onAddPerson,
                                onLeave,
                                onEdit,
                                onRemove,
                                onClose }) {
  const facts = bookingFacts(item);
  const manual = isManualItem(item);
  const othersToAdd = (members || []).filter(member => !item.participants?.some(person => person.memberId === member.id));
  const goingText = othersToAdd.length === 0 ? 'Everyone' : item.participants?.map(person => person.name).join(', ');
  const isShared = isGroup && members?.length > 1 && othersToAdd.length === 0;
  const canWriteNote = isShared && canChange;
  const hasFooter = (isGroup && isGoing) || (manual && canChange && (onEdit || onRemove));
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

        <h2 id="detail-title"><PlaceTitle item={item} placeName={placeName} loading={namesLoading} /></h2>
        {placeName && attribution && <p className="explore-attribution">{attribution}</p>}
        <dl className="detail-list">
          <Fact label="When" value={whenText(item)} />
          {isGroup && <Fact label="Going" value={goingText} />}
          {facts?.arrivalTime && <Fact label={facts.arrivalLabel} value={facts.arrivalTime} />}
          <Fact label="Meeting point" value={facts?.meetingPoint} />
          <Fact label="Drop-off" value={facts?.dropOff} />
          <Fact label="Booking reference" value={facts?.reference} />
          <Fact label="Provider" value={facts?.provider} />
          <Fact label="Check before you go" value={item.activity?.description} />
          {!canWriteNote && <Fact label="Note" value={item.memberNote} />}
        </dl>

        {facts && (
          <div className="detail-actions">
            {onAskAboutBooking && <button type="button" onClick={() => onAskAboutBooking(item)}>Ask about this booking</button>}
            {onViewOriginalDocument && <button type="button" onClick={() => onViewOriginalDocument(item)}>View original document</button>}
          </div>
        )}

        {canWriteNote && <PlanNote key={item.id} note={item.memberNote}
          others={members.filter(member => member.id !== currentMemberId)}
          onSave={note => onSaveNote(item, note)} />}
        {isGroup && canChange && othersToAdd.length > 0 && (
          <div className="add-people">
            <h3>Add people</h3>
            <ul className="people-list">
              {othersToAdd.map(member => (
                <li key={member.id}>
                  <span>{member.user.displayName}</span>
                  <button type="button" onClick={() => onAddPerson(item, member.id)}>Add</button>
                </li>
              ))}
            </ul>
          </div>
        )}
        {membershipError && <p className="status-message error">{membershipError}</p>}

        {conflicts.length > 0 && (
          <div className="modal-conflicts">
            <h3>Conflicts with</h3>
            {conflicts.map(conflict => {
              const firstIsThis = conflict.firstItemId === item.id;
              const otherId = firstIsThis ? conflict.secondItemId : conflict.firstItemId;
              const otherTitle = placeNames[otherId] || (firstIsThis ? conflict.secondItemTitle : conflict.firstItemTitle) || 'Untitled item';
              const suggestions = resolutionSuggestions[conflict.id] || [];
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
        {hasFooter && (
          <div className="detail-footer">
            {isGroup && isGoing && <button type="button" onClick={() => onLeave(item)}>Leave plan</button>}
            {manual && canChange && onEdit && <button type="button" onClick={() => onEdit(item)}>Edit</button>}
            {manual && canChange && onRemove && <button type="button" onClick={() => onRemove(item)}>Remove</button>}
          </div>
        )}
      </section>
    </div>
  );
}

export default ItineraryDetailModal;
