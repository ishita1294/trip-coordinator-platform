import { readUiSession, writeUiSession, uiKey } from './utils/uiSession.js';
import CreateTrip from './components/CreateTrip.jsx';
import { apiFetch } from './api/authenticatedApi.js';
import { useEffect, useState } from 'react';
import ItineraryTab from './components/ItineraryTab.jsx';
import { formatScheduleDate } from './utils/itineraryFormatting.js';
import { formatDayTime } from './utils/dateFormat.js';
import { cleanTitle } from './utils/itineraryDays.js';
import ExploreTab from './components/ExploreTab.jsx';
import TravelDocumentsTab from './components/TravelDocumentsTab.jsx';
import TravelAssistant from './components/TravelAssistant.jsx';
import InvitesPage from './components/InvitesPage.jsx';
import { readMyInvites } from './api/membersApi.js';
import GroupTab from './components/GroupTab.jsx';
import TripNotes from './components/TripNotes.jsx';
import { PlaceNamesContext, usePlaceNamesStore } from './hooks/usePlaceNames.js';
import NotificationBell from './components/NotificationBell.jsx';
import PushToggle from './components/PushToggle.jsx';
import SetupQuiz from './components/SetupQuiz.jsx';
import { logout } from './auth/session.js';

const TAB_TITLES = {
  itinerary: 'Itinerary',
  documents: 'Travel Documents',
  explore: 'Explore',
  assistant: 'Ask AI',
  people: 'Group',
};

function InviteLine({ count, onView }) {
  if (count === 0) return null;
  return <p className="invite-line">You have {count} trip {count === 1 ? 'invite' : 'invites'}
    {' '}<button type="button" className="link-button" onClick={onView}>View</button></p>;
}

function App({ currentUser }) {
  const currentUserId = currentUser.id;
  const [reload, setReload] = useState(0);
  const [trips, setTrips] = useState([]);
  const [selectedTripId, setSelectedTripId] = useState(null);
  const [membershipActor, setMembershipActor] = useState(null);
  const selectionKey=uiKey(currentUserId,'trip');
  const tabKey=uiKey(currentUserId,'tab');
  const [activeTab, setActiveTab] = useState(() => readUiSession(tabKey)?.tab || 'itinerary');
  useEffect(() => { writeUiSession(tabKey, { tab: activeTab }); }, [tabKey, activeTab]);
  function showNoTrip() {
    setSelectedTripId(null);
    setReload(value => value + 1);
  }
  /**
   * Runs after a trip has been created: reloads the trip list, opens the new trip and shows its Itinerary tab, so the person
   * never lands back on the previous trip (or its Explore tab) after pressing "Create a trip".
   */
  function openCreatedTrip(created) {
    if (created?.id != null) setSelectedTripId(created.id);
    setActiveTab('itinerary');
    setReload(value => value + 1);
  }
  const [invites, setInvites] = useState([]);
  const [inviteReload, setInviteReload] = useState(0);
  const [invitesOpen, setInvitesOpen] = useState(false);
  const [setupOpen, setSetupOpen] = useState(currentUser.needsSetup);
  useEffect(() => {
    readMyInvites().then(setInvites, () => setInvites([]));
  }, [inviteReload, currentUserId]);
  const [tripError, setTripError] = useState('');
  const [tripsLoading, setTripsLoading] = useState(true);

  useEffect(() => {
    const controller = new AbortController();
    setTripsLoading(true);setTripError('');
    async function loadTrips() {
      try {
        const response = await apiFetch('/api/trips', { signal: controller.signal });
        if (!response.ok) throw new Error('Unable to load trips.');
        const availableTrips = await response.json();
        const memberships = await Promise.all(availableTrips.map(async (trip) => {
          const response = await apiFetch(`/api/trips/${trip.id}/members`, { signal: controller.signal });
          if (response.status === 403 || response.status === 404) return null;
          if (!response.ok) throw new Error('Unable to load trip memberships.');
          const members = await response.json();
          const membership = members.find((member) => member.user.id === currentUserId);
          return membership ? { ...trip, memberId: membership.id, exploreMembers: members } : null;
        }));
        if (controller.signal.aborted) return;
        const userTrips = memberships.filter(Boolean);
        setTrips(userTrips);
        const saved = readUiSession(selectionKey)?.tripId;
        setSelectedTripId(previous => {
          if (membershipActor === currentUserId && userTrips.some(trip => trip.id === previous)) return previous;
          if (userTrips.some(trip => trip.id === saved)) return saved;
          return userTrips.length === 1 ? userTrips[0].id : null;
        });
        setMembershipActor(currentUserId);
      } catch (error) {
        if (!controller.signal.aborted) {
          setTrips([]);
          setMembershipActor(null);
          setTripError(error.message || 'Unable to load trips.');
        }
      } finally {
        if (!controller.signal.aborted) setTripsLoading(false);
      }
    }
    loadTrips();
    return () => controller.abort();
  }, [reload, currentUserId]);

  useEffect(() => {
    if (!tripsLoading && membershipActor === currentUserId && trips.some(trip => trip.id === selectedTripId)) {
      writeUiSession(selectionKey, { tripId: selectedTripId });
    }
  }, [tripsLoading, membershipActor, currentUserId, selectedTripId, trips, selectionKey]);

  const [bellRefresh, setBellRefresh] = useState(0);
  const [planAdded, setPlanAdded] = useState(0);
  const [itineraryReload, setItineraryReload] = useState(0);
  const [planChanged, setPlanChanged] = useState(0);
  const [reviewRequest, setReviewRequest] = useState(null);
  const [groupReload, setGroupReload] = useState(0);
  const [dayRequest, setDayRequest] = useState(null);
  const [itemRequest, setItemRequest] = useState(null);
  const [pollRequest, setPollRequest] = useState(null);

  function openFromNotification(notification) {
    if (notification.type === 'TRIP_INVITE') {
      setInviteReload(value => value + 1);
      setInvitesOpen(true);
      return;
    }
    if (notification.type === 'MEMBER_REMOVED') {
      showNoTrip();
      return;
    }
    if (trips.some(trip => trip.id === notification.tripId)) setSelectedTripId(notification.tripId);
    setInvitesOpen(false);
    if (/^(PROPOSAL|POLL)_/.test(notification.type)) {
      setActiveTab('people');
      // The Group tab may already be open, without what this notification is about.
      setGroupReload(value => value + 1);
    } else {
      setActiveTab(notification.type.startsWith('DOCUMENT_') ? 'documents' : 'itinerary');
    }
    const day = notification.link?.match(/\?day=([\d-]+)$/)?.[1];
    if (day) {
      setDayRequest({ tripId: notification.tripId, day });
      // The itinerary may have loaded before the change this notification is about.
      setPlanChanged(value => value + 1);
    }
    const itemId = notification.link?.match(/\/itinerary\/items\/(\d+)\?/)?.[1];
    if (notification.type === 'PLAN_MENTION' && itemId) setItemRequest({ tripId: notification.tripId, itemId: Number(itemId) });
    const pollId = notification.link?.match(/\/polls\/(\d+)$/)?.[1];
    if (notification.type === 'POLL_MENTION' && pollId) setPollRequest({ tripId: notification.tripId, pollId: Number(pollId) });
    const documentId = notification.link?.match(/\/documents\/(\d+)$/)?.[1];
    if (notification.type === 'DOCUMENT_READY' && documentId) {
      setReviewRequest({ tripId: notification.tripId, documentId: Number(documentId) });
    }
  }

  const accountBar = (
    <div className="account-bar">
      <span>{currentUser.name}</span>
      <NotificationBell onOpen={openFromNotification} refreshKey={bellRefresh} />
      <PushToggle />
      <button type="button" onClick={logout}>Sign out / switch account</button>
    </div>
  );
  const selectedTrip = membershipActor === currentUserId && trips.find((trip) => trip.id === selectedTripId);
  // A place added from the Ask AI chat reloads the itinerary like an Explore add does.
  const placeNames = usePlaceNamesStore(selectedTrip?.id ?? null, itineraryReload + planAdded);
  const [askRequest, setAskRequest] = useState(null);
  // Once opened, Ask AI stays mounted (hidden) so its place names and chat survive a tab switch.
  const [assistantOpened, setAssistantOpened] = useState(false);
  if (activeTab === 'assistant' && !assistantOpened) setAssistantOpened(true);
  const assistantPanel = assistantOpened && (
    <section className="app-shell" hidden={activeTab !== 'assistant'} key={`assistant:${currentUserId}:${askRequest?.key ?? ''}`}>
      <TravelAssistant actorId={currentUserId} tripId={selectedTrip?.id ?? null}
        initialBookingId={askRequest?.reservationId ?? null} initialQuestion={askRequest?.question ?? null}
        onPlanAdded={() => setPlanAdded(value => value + 1)} onPlanChanged={() => setPlanChanged(value => value + 1)} />
    </section>
  );
  function openAcceptedTrip(invite) {
    openCreatedTrip({ id: invite.tripId });
    setInviteReload(value => value + 1);
    setInvitesOpen(false);
  }
  const inviteLine = <InviteLine count={invites.length} onView={() => setInvitesOpen(true)} />;
  if (setupOpen) {
    return <main className="app-shell"><SetupQuiz onClose={() => setSetupOpen(false)} /></main>;
  }
  if (invitesOpen) {
    return <PlaceNamesContext.Provider value={placeNames}>
      <div className="account-bar-top">{accountBar}</div>
      <main className="app-shell">
        <InvitesPage invites={invites} onChanged={() => setInviteReload(value => value + 1)}
          onClose={() => setInvitesOpen(false)}
          onAccepted={openAcceptedTrip} />
      </main>
      {assistantPanel}
    </PlaceNamesContext.Provider>;
  }
  if (!selectedTrip) {
    const noTripsText = trips.length ? 'Choose a trip to continue.' : 'No trips found for this user.';
    return <PlaceNamesContext.Provider value={placeNames}>
      <div className="account-bar-top">{accountBar}</div>
      <main className="app-shell">
        <button type="button" onClick={() => setActiveTab('assistant')}>Ask AI</button>
        {inviteLine}
        <p className={`status-message${tripError ? ' error' : ''}`}>
          {tripsLoading ? 'Loading trips...' : tripError || noTripsText}
        </p>
        {!tripsLoading && membershipActor === currentUserId && trips.length > 0 &&
          <label>Your trip<select value="" onChange={event => setSelectedTripId(Number(event.target.value))}>
            <option value="">Choose a trip</option>
            {trips.map(trip => <option key={trip.id} value={trip.id}>{trip.name}</option>)}</select></label>}
        {!tripsLoading && <CreateTrip onCreated={openCreatedTrip} />}
      </main>
      {assistantPanel}
    </PlaceNamesContext.Provider>;
  }
  return <PlaceNamesContext.Provider value={placeNames}>
    <TripWorkspace key={`${currentUserId}:${selectedTrip.id}`} trip={selectedTrip} trips={trips} actorId={currentUserId}
      accountBar={accountBar} inviteLine={inviteLine} reviewDocumentId={reviewRequest?.tripId === selectedTrip.id ? reviewRequest.documentId : null}
      onReviewStarted={() => setReviewRequest(null)} onDocumentSettled={() => setBellRefresh(value => value + 1)}
      reloadKey={itineraryReload + planAdded + planChanged} reloadItinerary={() => setItineraryReload(value => value + 1)} onAskAbout={setAskRequest} onTripCreated={openCreatedTrip} onTripChange={setSelectedTripId} onLeft={showNoTrip}
      onTripChanged={() => setReload(value => value + 1)} activeTab={activeTab} setActiveTab={setActiveTab}
      groupReload={groupReload} showDay={dayRequest?.tripId === selectedTrip.id ? dayRequest.day : null}
      onDayShown={() => setDayRequest(null)}
      showItem={itemRequest?.tripId === selectedTrip.id ? itemRequest.itemId : null} onItemShown={() => setItemRequest(null)}
      showPoll={pollRequest?.tripId === selectedTrip.id ? pollRequest.pollId : null} onPollShown={() => setPollRequest(null)} />
    {assistantPanel}
  </PlaceNamesContext.Provider>;
}

export function questionAboutBooking(item) {
  return `What do I need to know about “${cleanTitle(item.title)}” on ${formatDayTime(item.startDateTime)}? `
    + 'Please cover when to arrive, where to meet and the cancellation rules.';
}

function rememberExploreDay(trip, actorId, date) {
  const key = uiKey(actorId, 'explore', trip.id);
  const traveller = trip.exploreMembers?.find(member => member.id === trip.memberId)?.user.id ?? actorId;
  writeUiSession(key, { ...(readUiSession(key) || {}), version: 1, userId: String(traveller), selectedDay: date, dayExplicit: true,
    windowId: null, windowContext: null, openEnded: false });
}

function TripWorkspace({
  trip, trips, actorId, accountBar, inviteLine, reviewDocumentId, onReviewStarted, onDocumentSettled, reloadKey, reloadItinerary,
  onTripChange, onTripChanged, onTripCreated, onLeft, onAskAbout, activeTab, setActiveTab, groupReload, showDay, onDayShown,
  showItem, onItemShown, showPoll, onPollShown,
}) {
  const tripId = trip.id;
  const memberId = trip.memberId;
  const [summary, setSummary] = useState({ items: 0, clashes: 0 });
  const [creating, setCreating] = useState(false);

  function openExplore(date) {
    if (date) rememberExploreDay(trip, actorId, date);
    setActiveTab('explore');
  }

  function forgetSavedChat() {
    try { localStorage.removeItem(uiKey(actorId, 'assistant-active')); } catch { /* Nothing to forget. */ }
  }

  function askAbout(item) {
    const reservationId = item.reservation?.id ?? null;
    if (reservationId != null) forgetSavedChat();
    onAskAbout({ reservationId, question: questionAboutBooking(item), key: Date.now() });
    setActiveTab('assistant');
  }

  async function viewOriginalDocument(item) {
    const documentId = item.reservation?.confirmedBookingSource?.documentId ?? item.reservation?.documentId;
    if (documentId == null) { setActiveTab('documents'); return; }
    try {
      const response = await apiFetch(`/api/trips/${tripId}/documents/${documentId}/download-url`);
      const url = new URL((await response.json()).url);
      if (!response.ok || url.protocol !== 'https:') throw new Error('The original document is not available.');
      window.open(url.href, '_blank', 'noopener');
    } catch {
      setActiveTab('documents');
    }
  }

  return (
    <>
      <main className="app-shell">
        <header className="application-header">
          <div className="application-brand">Travel Intelligence</div>
          <div className="trip-selector">
            <label htmlFor="active-trip">Your trip</label>
            <select id="active-trip" value={tripId} onChange={(event) => onTripChange(Number(event.target.value))}>
              {trips.map((option) => <option key={option.id} value={option.id}>{option.name}</option>)}
            </select>
          </div>
          <CreateTrip onCreated={onTripCreated} onOpenChange={setCreating} />
          {inviteLine}
          {accountBar}
        </header>

        <div hidden={creating}>
        <nav className="trip-tabs" aria-label="Trip sections">
          <button type="button" aria-pressed={activeTab === 'itinerary'}
                  onClick={() => setActiveTab('itinerary')}>Itinerary</button>
          <button type="button" aria-pressed={activeTab === 'documents'}
                  onClick={() => setActiveTab('documents')}>Travel Documents</button>
          <button type="button" aria-pressed={activeTab === 'explore'} onClick={() => setActiveTab('explore')}>Explore</button>
          <button type="button" aria-pressed={activeTab === 'assistant'} onClick={() => setActiveTab('assistant')}>Ask AI</button>
          <button type="button" aria-pressed={activeTab === 'people'} onClick={() => setActiveTab('people')}>Group</button>
        </nav>

        <section className="page-header">
          <div>
            <h1>{TAB_TITLES[activeTab]}</h1>
            <p className="trip-date-range">{formatScheduleDate(trip.startDate)} – {formatScheduleDate(trip.endDate)}</p>
          </div>
          <div className="summary" hidden={activeTab !== 'itinerary'}>
            <span>{summary.items} {summary.items === 1 ? 'item' : 'items'}</span>
            {summary.clashes > 0 && <span>{summary.clashes} {summary.clashes === 1 ? 'clash to fix' : 'clashes to fix'}</span>}
          </div>
        </section>

        {activeTab === 'itinerary' && <TripNotes key={`${trip.id}:${trip.tripNotes ?? ''}`} trip={trip} onSaved={onTripChanged} />}

        {activeTab === 'documents' &&
          <TravelDocumentsTab tripId={tripId} memberId={memberId} onCommitmentSaved={reloadItinerary}
            onTripChanged={onTripChanged} reviewDocumentId={reviewDocumentId} onReviewStarted={onReviewStarted}
            onDocumentSettled={onDocumentSettled} />}

        {activeTab === 'people' && <GroupTab tripId={tripId} actorId={actorId} onLeft={onLeft} onItineraryChanged={reloadItinerary}
          reloadKey={groupReload} showPoll={showPoll} onPollShown={onPollShown} />}

        {activeTab === 'explore' &&
          <ExploreTab actorId={trip.exploreMembers?.find(member => member.id === trip.memberId)?.user.id}
            tripId={tripId}
            onItineraryChanged={reloadItinerary} isGroup={trip.tripType === 'GROUP'} />}

        <ItineraryTab trip={trip} hidden={activeTab !== 'itinerary'} reloadKey={reloadKey} onSummary={setSummary}
          onOpenExplore={openExplore} onAskAbout={askAbout} onViewDocument={viewOriginalDocument}
          onOpenDocuments={() => setActiveTab('documents')} showDay={showDay} onDayShown={onDayShown}
          showItem={showItem} onItemShown={onItemShown} />
        </div>
      </main>
    </>
  );
}

export default App;
