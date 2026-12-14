import { useEffect, useMemo, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import {
  addPerson, createItem, deleteItem, explainItemError, leavePlan,
  loadFreeTime, loadFreeTogether, loadSuggestedZone, saveItemNote, updateItem,
} from '../api/itineraryApi.js';
import { formatDay } from '../utils/dateFormat.js';
import { buildItineraryDays, cleanTitle } from '../utils/itineraryDays.js';
import { STOP_LABEL } from '../utils/stopNames.js';
import ConflictTable from './ConflictTable.jsx';
import ItineraryDetailModal from './ItineraryDetailModal.jsx';
import ItineraryItemForm from './ItineraryItemForm.jsx';
import ItineraryTimeline from './ItineraryTimeline.jsx';
import useConflictResolution from './useConflictResolution.js';
import { usePlaceNames } from '../hooks/usePlaceNames.js';

const travellerId = trip => trip.exploreMembers?.find(member => member.id === trip.memberId)?.user.id;

async function fetchItinerary(trip) {
  const [itemsResponse, conflictsResponse] = await Promise.all([
    apiFetch(`/api/trips/${trip.id}/itinerary/items`),
    apiFetch(`/api/trips/${trip.id}/members/${trip.memberId}/itinerary/conflicts`),
  ]);
  const itemsData = await itemsResponse.json();
  const missingItinerary = itemsResponse.status === 404 && itemsData.message === 'Itinerary not found for this trip';
  if ((!itemsResponse.ok && !missingItinerary) || !conflictsResponse.ok) throw new Error('Unable to load itinerary data.');
  const conflictsData = await conflictsResponse.json();
  const userId = travellerId(trip);
  const noFreeTime = { windows: [], hours: null };
  const [freeTime, together] = await Promise.all([
    userId == null ? noFreeTime : loadFreeTime(trip.id, userId).catch(() => noFreeTime),
    trip.tripType === 'GROUP' ? loadFreeTogether(trip.id).catch(() => []) : [],
  ]);
  return {
    together,
    items: Array.isArray(itemsData) ? itemsData : [],
    conflicts: Array.isArray(conflictsData) ? conflictsData : [],
    windows: freeTime.windows,
    hours: freeTime.hours,
  };
}

// Empty for an Explore stop whose place name isn't loaded.
function shownName(names, id, title) {
  return names[id] || (title && title !== STOP_LABEL ? cleanTitle(title) : '');
}

function clashNotice(savedItem, conflicts, names) {
  const clash = conflicts.find(conflict => conflict.status === 'OPEN'
    && (conflict.firstItemId === savedItem?.id || conflict.secondItemId === savedItem?.id));
  if (!clash) return '';
  const name = clash.firstItemId === savedItem.id
    ? shownName(names, clash.secondItemId, clash.secondItemTitle)
    : shownName(names, clash.firstItemId, clash.firstItemTitle);
  const other = name ? `“${name}”` : 'another plan';
  return `Saved - but it overlaps with ${other}. Open the item and choose “Suggest resolutions”, or keep both.`;
}

export default function ItineraryTab({
  trip, hidden, reloadKey, onSummary, onOpenExplore, onAskAbout, onViewDocument, onOpenDocuments, showDay, onDayShown,
  showItem, onItemShown,
}) {
  const [data, setData] = useState({ items: [], conflicts: [], windows: [], hours: null, together: [] });
  const [suggestedZone, setSuggestedZone] = useState('');
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState('');
  const [selectedItem, setSelectedItem] = useState(null);
  const [selectedConflict, setSelectedConflict] = useState(null);
  const [form, setForm] = useState(null);
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');
  const [onlyMine, setOnlyMine] = useState(false);
  const [membershipError, setMembershipError] = useState('');
  const placeNames = usePlaceNames();

  async function reload() {
    try {
      const loaded = await fetchItinerary(trip);
      setData(loaded);
      setError('');
      return loaded;
    } catch (failure) {
      setError(failure.message || 'Something went wrong.');
      return null;
    } finally {
      setIsLoading(false);
    }
  }
  const resolution = useConflictResolution({ tripId: trip.id, memberId: trip.memberId, reloadItinerary: reload,
    updateSelectedItem: updated => setSelectedItem(current => (current?.id === updated.id ? updated : current)) });
  useEffect(() => { reload(); }, [reloadKey]);
  useEffect(() => {
    if (!showDay || isLoading || hidden) return;
    document.getElementById(`day-${showDay}`)?.scrollIntoView?.();
    onDayShown();
  }, [showDay, isLoading, hidden]);
  useEffect(() => {
    if (!showItem || hidden) return;
    // Reloaded first, so the plan shows the note that was just written.
    reload().then(loaded => {
      const item = loaded?.items.find(found => found.id === showItem);
      if (item) openItem(item);
      onItemShown();
    });
  }, [showItem, hidden]);
  const shownNames = Object.keys(placeNames.names).length > 0;

  const openConflicts = useMemo(() => data.conflicts.filter(conflict => conflict.status === 'OPEN'), [data.conflicts]);
  const isGroup = trip.tripType === 'GROUP';
  const isGoing = item => item.participants?.some(person => person.memberId === trip.memberId);
  const days = useMemo(() => {
    const range = { tripStart: trip.startDate, tripEnd: trip.endDate };
    const items = isGroup && onlyMine ? data.items.filter(isGoing) : data.items;
    return buildItineraryDays({ ...range, items, windows: data.windows, hours: data.hours });
  }, [trip.startDate, trip.endDate, data.items, data.windows, data.hours, isGroup, onlyMine, trip.memberId]);
  useEffect(() => { onSummary?.({ items: data.items.length, clashes: openConflicts.length }); }, [data.items.length, openConflicts.length]);

  const idsOf = list => new Set(list.flatMap(conflict => [conflict.firstItemId, conflict.secondItemId].filter(Boolean)));
  const conflictedItemIds = idsOf(openConflicts);
  const highlightedItemIds = idsOf(selectedConflict ? [selectedConflict] : []);
  const selectedItemConflicts = selectedItem
    ? openConflicts.filter(conflict => conflict.firstItemId === selectedItem.id || conflict.secondItemId === selectedItem.id) : [];

  function openItem(item) {
    resolution.clearMessages();
    setNotice('');
    setMembershipError('');
    setSelectedItem(item);
  }

  function openForm(next) {
    setFormError('');
    setSuggestedZone('');
    setForm(next);
    const hasZone = next?.item && (next.item.timeZone || next.item.reservation?.scheduleTimeZone);
    if (next && !hasZone) loadSuggestedZone(trip.id).then(setSuggestedZone);
  }

  async function saveItem(values) {
    setSaving(true);
    setFormError('');
    try {
      const saved = form.item ? await updateItem(trip.id, form.item.id, values) : await createItem(trip.id, values);
      const loaded = await reload();
      if (!form.item) placeNames.refresh();
      const name = shownName(placeNames.names, saved.id, saved.title);
      const saidSaved = `Saved${name ? ` “${name}”` : ''} on ${formatDay(saved.startDateTime)}.`;
      setNotice(clashNotice(saved, loaded?.conflicts || [], placeNames.names) || saidSaved);
      setForm(null);
      setSelectedItem(null);
    } catch (failure) {
      setFormError(explainItemError(failure, { trip }));
    } finally {
      setSaving(false);
    }
  }

  async function removeItem(item) {
    const name = shownName(placeNames.names, item.id, item.title);
    if (!window.confirm(`Remove ${name ? `“${name}”` : 'this plan'} from your itinerary?`)) return;
    try {
      await deleteItem(trip.id, item.id);
      setSelectedItem(null);
      await reload();
      placeNames.refresh();
      setNotice(name ? `Removed “${name}”.` : 'Removed the plan.');
    } catch (failure) {
      setNotice(explainItemError(failure, { trip }));
    }
  }

  async function changeMembership(item, change) {
    setMembershipError('');
    try {
      await change();
      const loaded = await reload();
      setSelectedItem(loaded?.items.find(found => found.id === item.id) || null);
    } catch (failure) {
      setMembershipError(failure.message);
    }
  }
  const addToItem = (item, memberId) => changeMembership(item, () => addPerson(trip.id, item.id, memberId));
  const leaveItem = item => changeMembership(item, () => leavePlan(trip.id, item.id));

  async function saveNote(item, note) {
    await saveItemNote(trip.id, item.id, note);
    const loaded = await reload();
    setSelectedItem(loaded?.items.find(found => found.id === item.id) || null);
  }
  const isOwner = trip.exploreMembers?.some(member => member.id === trip.memberId && member.role === 'OWNER');

  return (
    <div hidden={hidden}>
      {isLoading && <p className="status-message">Loading itinerary...</p>}
      {error && <p className="status-message error">{error}</p>}
      {!isLoading && !error && (
        <>
          <section className="content-section">
            <div className="schedule-heading">
              <h2>Schedule</h2>
              <button type="button" onClick={() => openForm({ item: null, preset: null })}>Add to itinerary</button>
            </div>
            {isGroup && (
              <label className="only-mine-switch">
                <input type="checkbox" checked={onlyMine} onChange={event => setOnlyMine(event.target.checked)} />
                Only my plans
              </label>
            )}
            {notice && <p className="status-message" role="status">{notice}</p>}
            {data.items.length === 0 && (
              <div className="itinerary-empty">
                <h3>Your itinerary is ready to take shape</h3>
                <p>Nothing is booked or planned for {trip.name} yet. Upload a booking in Travel Documents, or add something yourself.</p>
                <button type="button" onClick={onOpenDocuments}>Open Travel Documents</button>
              </div>
            )}
            <div className="timeline">
              <ItineraryTimeline days={days} placeNames={placeNames.names} namesLoading={placeNames.loading}
                together={data.together}
                tripId={trip.id} userId={travellerId(trip)} onTimesChanged={reload}
                conflictedItemIds={conflictedItemIds}
                memberCount={isGroup ? trip.exploreMembers?.length : null} currentMemberId={trip.memberId}
                highlightedItemIds={highlightedItemIds} selectedItemId={selectedItem?.id} onSelectItem={openItem}
                onFindThingsToDo={onOpenExplore}
                onAddToDay={(date, window) => openForm({ item: null, preset: presetFor(date, window) })} />
            </div>
            {shownNames && placeNames.attribution && <p className="explore-attribution">{placeNames.attribution}</p>}
          </section>

          {openConflicts.length > 0 && (
            <section className="content-section">
              <h2>Clashes to fix</h2>
              <ConflictTable conflicts={openConflicts} selectedConflictId={selectedConflict?.id} onConflictSelect={setSelectedConflict}
                placeNames={placeNames.names} />
            </section>
          )}

          {selectedItem && (
            <ItineraryDetailModal item={selectedItem} placeName={placeNames.names[selectedItem.id]} placeNames={placeNames.names}
              namesLoading={placeNames.loading}
              attribution={placeNames.attribution} conflicts={selectedItemConflicts} {...resolution}
              onSuggestResolutions={resolution.suggestResolutions} onApplyResolution={resolution.applyConflictResolution}
              onAskAboutBooking={onAskAbout} onViewOriginalDocument={onViewDocument}
              isGroup={isGroup} isGoing={isGoing(selectedItem)} canChange={isGoing(selectedItem) || isOwner}
              members={trip.exploreMembers} membershipError={membershipError}
              currentMemberId={trip.memberId} onSaveNote={saveNote}
              onAddPerson={addToItem} onLeave={leaveItem}
              onEdit={item => openForm({ item, preset: null })} onRemove={removeItem}
              onClose={() => { setSelectedItem(null); resolution.reset(); }} />
          )}
          {form && <ItineraryItemForm trip={trip} item={form.item} preset={form.preset} suggestedZone={suggestedZone}
            placeName={form.item ? placeNames.names[form.item.id] : ''}
            busy={saving} error={formError}
            onSave={saveItem} onCancel={() => setForm(null)} />}
        </>
      )}
    </div>
  );
}

function presetFor(date, window) {
  const start = window?.localEarliestStart?.slice(11, 16) || '';
  const endsSameDay = window?.localLatestEnd?.slice(0, 10) === date;
  return { date, start, end: endsSameDay ? window.localLatestEnd.slice(11, 16) : '' };
}
