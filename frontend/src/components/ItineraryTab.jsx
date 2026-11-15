import { useEffect, useMemo, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { createItem, deleteItem, explainItemError, loadFreeWindows, updateItem } from '../api/itineraryApi.js';
import { formatDay } from '../utils/dateFormat.js';
import { buildItineraryDays, cleanTitle } from '../utils/itineraryDays.js';
import ConflictTable from './ConflictTable.jsx';
import ItineraryDetailModal from './ItineraryDetailModal.jsx';
import ItineraryItemForm from './ItineraryItemForm.jsx';
import ItineraryTimeline from './ItineraryTimeline.jsx';
import useConflictResolution from './useConflictResolution.js';

/** The user's account number for this trip's member, which the free-time request needs. */
const travellerId = trip => trip.exploreMembers?.find(member => member.id === trip.memberId)?.user.id;

/** Reads the items, the clashes and (best effort) the free time of a trip; free time never blocks the rest. */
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
  const windows = userId == null ? [] : await loadFreeWindows(trip.id, userId).catch(() => []);
  return {
    items: Array.isArray(itemsData) ? itemsData : [],
    conflicts: Array.isArray(conflictsData) ? conflictsData : [],
    windows,
  };
}

/** A plain sentence about a clash an item has just been involved in, or '' when it clashes with nothing. */
function clashNotice(savedItem, conflicts) {
  const clash = conflicts.find(conflict => conflict.status === 'OPEN'
    && (conflict.firstItemId === savedItem?.id || conflict.secondItemId === savedItem?.id));
  if (!clash) return '';
  const other = clash.firstItemId === savedItem.id ? clash.secondItemTitle : clash.firstItemTitle;
  const name = cleanTitle(other || 'another item');
  return `Saved - but it overlaps with “${name}”. Open the item and choose “Suggest resolutions”, or keep both.`;
}

/**
 * The Itinerary tab: every trip day with its bookings and free time, clashes to fix, and adding, editing and removing
 * items by hand. It stays mounted while hidden so other tabs can ask it to reload through `reloadKey`.
 * `onSummary` tells the page header how many items and clashes there are.
 */
export default function ItineraryTab({ trip, hidden, reloadKey, onSummary, onOpenExplore, onAskAbout, onViewDocument, onOpenDocuments }) {
  const [data, setData] = useState({ items: [], conflicts: [], windows: [] });
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState('');
  const [selectedItem, setSelectedItem] = useState(null);
  const [selectedConflict, setSelectedConflict] = useState(null);
  const [form, setForm] = useState(null);
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');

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

  const openConflicts = useMemo(() => data.conflicts.filter(conflict => conflict.status === 'OPEN'), [data.conflicts]);
  const days = useMemo(() => {
    const range = { tripStart: trip.startDate, tripEnd: trip.endDate };
    return buildItineraryDays({ ...range, items: data.items, windows: data.windows });
  }, [trip.startDate, trip.endDate, data.items, data.windows]);
  useEffect(() => { onSummary?.({ items: data.items.length, clashes: openConflicts.length }); }, [data.items.length, openConflicts.length]);

  const idsOf = list => new Set(list.flatMap(conflict => [conflict.firstItemId, conflict.secondItemId].filter(Boolean)));
  const conflictedItemIds = idsOf(openConflicts);
  const highlightedItemIds = idsOf(selectedConflict ? [selectedConflict] : []);
  const selectedItemConflicts = selectedItem
    ? openConflicts.filter(conflict => conflict.firstItemId === selectedItem.id || conflict.secondItemId === selectedItem.id) : [];

  function openItem(item) {
    resolution.clearMessages();
    setNotice('');
    setSelectedItem(item);
  }

  function openForm(next) {
    setFormError('');
    setForm(next);
  }

  /** Adds or updates an item, reloads, and says in plain words if it now overlaps something. */
  async function saveItem(values) {
    setSaving(true);
    setFormError('');
    try {
      const forMembers = trip.tripType === 'GROUP';
      const saved = form.item ? await updateItem(trip.id, form.item.id, values)
        : await createItem(trip.id, { ...values, forMembers }, trip.memberId);
      const loaded = await reload();
      const saidSaved = `Saved “${cleanTitle(saved.title)}” on ${formatDay(saved.startDateTime)}.`;
      setNotice(clashNotice(saved, loaded?.conflicts || []) || saidSaved);
      setForm(null);
      setSelectedItem(null);
    } catch (failure) {
      setFormError(explainItemError(failure, { trip }));
    } finally {
      setSaving(false);
    }
  }

  /** Removes a hand-made item after the traveller confirms. */
  async function removeItem(item) {
    if (!window.confirm(`Remove “${cleanTitle(item.title)}” from your itinerary?`)) return;
    try {
      await deleteItem(trip.id, item.id);
      setSelectedItem(null);
      await reload();
      setNotice(`Removed “${cleanTitle(item.title)}”.`);
    } catch (failure) {
      setNotice(explainItemError(failure, { trip }));
    }
  }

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
            {notice && <p className="status-message" role="status">{notice}</p>}
            {data.items.length === 0 && (
              <div className="itinerary-empty">
                <h3>Your itinerary is ready to take shape</h3>
                <p>Nothing is booked or planned for {trip.name} yet. Upload a booking in Travel Documents, or add something yourself.</p>
                <button type="button" onClick={onOpenDocuments}>Open Travel Documents</button>
              </div>
            )}
            <div className="timeline">
              <ItineraryTimeline days={days} conflictedItemIds={conflictedItemIds} highlightedItemIds={highlightedItemIds}
                selectedItemId={selectedItem?.id} onSelectItem={openItem} onFindThingsToDo={onOpenExplore}
                onAddToDay={(date, window) => openForm({ item: null, preset: presetFor(date, window) })} />
            </div>
          </section>

          {openConflicts.length > 0 && (
            <section className="content-section">
              <h2>Clashes to fix</h2>
              <ConflictTable conflicts={openConflicts} selectedConflictId={selectedConflict?.id} onConflictSelect={setSelectedConflict} />
            </section>
          )}

          {selectedItem && (
            <ItineraryDetailModal item={selectedItem} conflicts={selectedItemConflicts} {...resolution}
              onSuggestResolutions={resolution.suggestResolutions} onApplyResolution={resolution.applyConflictResolution}
              onAskAboutBooking={onAskAbout} onViewOriginalDocument={onViewDocument}
              onEdit={item => openForm({ item, preset: null })} onRemove={removeItem}
              onClose={() => { setSelectedItem(null); resolution.reset(); }} />
          )}
          {form && <ItineraryItemForm trip={trip} item={form.item} preset={form.preset} busy={saving} error={formError}
            onSave={saveItem} onCancel={() => setForm(null)} />}
        </>
      )}
    </div>
  );
}

/** The day and, when the gap is known, the clock times to pre-fill when adding something to a free window. */
function presetFor(date, window) {
  const start = window?.localEarliestStart?.slice(11, 16) || '';
  const endsSameDay = window?.localLatestEnd?.slice(0, 10) === date;
  return { date, start, end: endsSameDay ? window.localLatestEnd.slice(11, 16) : '' };
}
