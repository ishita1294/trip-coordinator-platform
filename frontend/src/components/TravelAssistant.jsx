import { Fragment, useEffect, useRef, useState } from 'react';
import * as api from '../api/assistantApi.js';
import { formatTime, isAllDay } from '../utils/dateFormat.js';
import { activityLabel } from './ActivityChoice.jsx';
import AssistantChanges from './AssistantChanges.jsx';
import PlacePlan from './PlacePlan.jsx';
import { ProposedPlaces } from './FindForEveryone.jsx';
import PlanThese, { PickBox, usePicks } from './PlanThese.jsx';
import { UNNAMED_STOP_LABEL } from '../utils/stopNames.js';
import { readUiSession, writeUiSession, uiKey } from '../utils/uiSession.js';
import './TravelAssistant.css';

function deviceTimeZone() {
  try { return Intl.DateTimeFormat().resolvedOptions().timeZone || null; }
  catch { return null; }
}

function errorMessage(error) {
  if (error?.status === 503) return 'Ask AI is not available right now. Please try again later.';
  if ([401, 403, 404].includes(error?.status)) return 'This conversation is unavailable. Check your sign-in and trip access.';
  if (error?.status === 409) return 'Another message may still be processing. Check the reply status before sending again.';
  if (error?.status === 400) return 'Your message could not be accepted. Check it before trying again.';
  return 'We couldn’t retrieve a reply. The server may still be processing your message.';
}

function mergeMessages(previous, incoming) {
  const messages = new Map(previous.map(message => [message.sequence, message]));
  for (const message of incoming) {
    if (!message || !Number.isInteger(message.sequence) || message.sequence < 1 ||
        !['USER', 'ASSISTANT'].includes(message.role) || typeof message.content !== 'string') {
      throw new Error('Invalid conversation message.');
    }
    messages.set(message.sequence, message);
  }
  return [...messages.values()].sort((a, b) => a.sequence - b.sequence);
}

const NO_PLACES = { cards: [], timeZone: null, windowId: null, startAt: null };
const PLACE_TOKEN = /\{place:([^{}]*)\}/g;

function shownNames(shown) {
  return new Map(shown.group ? shown.group.places.map(place => [place.placeId, place.name])
    : shown.cards.map(card => [card.place.placeId, card.name]));
}

// A null label means the name is still loading.
function placeLabels(content, names, savedIds, details = {}, loading = false, unnamedLabel = null) {
  for (const [placeId, found] of Object.entries(details)) {
    if (found.status === 'ready' && !names.has(placeId)) names.set(placeId, found.place.name);
  }
  const labels = new Map();
  let unnamed = 0;
  const ids = [...[...content.matchAll(PLACE_TOKEN)].map(match => match[1]), ...savedIds];
  for (const placeId of ids) {
    if (labels.has(placeId)) continue;
    const name = names.get(placeId);
    if (name) labels.set(placeId, name);
    else labels.set(placeId, loading ? null : unnamedLabel || `Suggested place ${++unnamed}`);
  }
  return labels;
}

function NameBar() {
  return <span className="name-bar" role="status" aria-label="Loading place name" />;
}

function inlineMessageText(text, labels) {
  const named = value => value.split(/(\{place:[^{}]*\})/g).map((piece, index) => {
    const placeId = piece.match(/^\{place:([^{}]*)\}$/)?.[1];
    if (placeId === undefined) return piece;
    const label = labels.get(placeId);
    return label === null ? <NameBar key={index} /> : label ?? piece;
  });
  return text.split(/(`[^`\n]+`|\*\*[^*\n]+\*\*|\*[^*\n]+\*)/g).map((part, index) => {
    if (index % 2 === 0) return <Fragment key={index}>{named(part)}</Fragment>;
    if (part.startsWith('`') && part.endsWith('`') && part.length > 2) return <code key={index}>{named(part.slice(1, -1))}</code>;
    if (part.startsWith('**') && part.endsWith('**') && part.length > 4) return <strong key={index}>{named(part.slice(2, -2))}</strong>;
    if (part.startsWith('*') && part.endsWith('*') && part.length > 2) return <em key={index}>{named(part.slice(1, -1))}</em>;
    return part;
  });
}

function formattedMessageBlocks(content, labels) {
  const blocks = [];
  let lines = [], kind = null, start = 1;
  function flush() {
    if (!lines.length) return;
    const key = blocks.length;
    if (kind === 'ul' || kind === 'ol') {
      const items = lines.map((line, index) => <li key={index}>{inlineMessageText(line, labels)}</li>);
      blocks.push(kind === 'ul' ? <ul key={key}>{items}</ul> : <ol key={key} start={start}>{items}</ol>);
    } else blocks.push(<p key={key}>{inlineMessageText(lines.join('\n'), labels)}</p>);
    lines = [];
  }
  for (const line of content.split('\n')) {
    if (!line.trim()) { flush(); kind = null; continue; }
    const bullet = line.match(/^\s*[-*] +(.+)$/);
    const numbered = line.match(/^\s*(\d+)\. +(.+)$/);
    const nextKind = bullet ? 'ul' : numbered ? 'ol' : 'p';
    if (kind !== nextKind) { flush(); kind = nextKind; start = numbered ? Number(numbered[1]) : 1; }
    lines.push(bullet ? bullet[1] : numbered ? numbered[2] : line);
  }
  flush();
  return blocks;
}

// The backend appends a "Sources:" footer to answers. It is never shown as text: readable labels replace it, and
// any part of it that is not a recognised source is dropped rather than leaking database IDs into the chat.
function zoneLabel(value, zone) {
  if (!zone) return '';
  try {
    const parts = new Intl.DateTimeFormat('en-US', { timeZone: zone, timeZoneName: 'short' }).formatToParts(new Date(value));
    return parts.find(part => part.type === 'timeZoneName')?.value || '';
  } catch {
    return '';
  }
}

// Place names from the cards and details loaded in this chat.
function namesInChat(placeCards, placeDetails) {
  const names = new Map();
  for (const shown of Object.values(placeCards)) {
    for (const [placeId, name] of shownNames(shown)) {
      if (placeId && name) names.set(placeId, name);
    }
  }
  for (const [placeId, found] of Object.entries(placeDetails)) {
    if (found.status === 'ready' && !names.has(placeId)) names.set(placeId, found.place.name);
  }
  return names;
}

function PlaceCards({ shown, tripId, picks, onPlanAdded }) {
  const { timeZone, windowId, startAt, startPlaceId } = shown;
  const cards = shown.cards.filter(card => card?.place?.placeId && typeof card.name === 'string');
  if (!cards.length) return null;
  const zoneText = zoneLabel(cards[0].place.visitStartsAt, timeZone);
  const clock = value => formatTime(value, { zone: timeZone });
  const openText = place => {
    if (!place.opensAt || !place.closesAt) return 'Opening hours not listed';
    if (isAllDay(place.opensAt, place.closesAt)) return 'Open 24 hours';
    return `Open ${clock(place.opensAt)} – ${clock(place.closesAt)}${place.usualHours ? ' (usual hours)' : ''}`;
  };
  return <section className="assistant-places" aria-label="Suggested places">
    <p className="assistant-places-label">Google places{zoneText && ` · times in ${zoneText}`}</p>
    <ul>{cards.map(({ place, name }) => <li key={place.placeId} className="assistant-place">
      {tripId != null && windowId && zoneText && <PickBox placeId={place.placeId} name={name} picks={picks} />}
      <strong>{name}</strong>
      {place.travelMinutes != null && <span>{place.travelMinutes} min travel</span>}
      {zoneText ? <span>Earliest visit {clock(place.visitStartsAt)} – {clock(place.visitEndsAt)}</span>
        : <span>Times unavailable: the time zone is unknown</span>}
      {zoneText && <span>{openText(place)}</span>}
      {tripId != null && windowId && zoneText
        && <PlacePlan tripId={tripId} windowId={windowId} startAt={startAt} startPlaceId={startPlaceId} timeZone={timeZone}
          place={place} onAdded={onPlanAdded} />}
    </li>)}</ul>
    <Credits attributions={cards.flatMap(card => card.attributions || [])} />
  </section>;
}

function Credits({ attributions }) {
  const sources = [...new Map(attributions.map(source => [`${source.name}|${source.uri}`, source])).values()];
  if (!sources.length) return null;
  return <p className="assistant-places-sources">{sources.map((source, index) => <span key={index}>
    {index > 0 && ' · '}{/^https:\/\//i.test(source.uri || '')
      ? <a href={source.uri} target="_blank" rel="noreferrer">{source.name}</a> : source.name}</span>)}</p>;
}

function SavedPlaces({ placeIds, labels, details, loading, onShowDetails, tripId, windowId, startAt, startPlaceId, minutes, picks,
  onPlanAdded }) {
  return <section className="assistant-places" aria-label="Suggested places">
    <p className="assistant-places-label">Google places</p>
    <ul>{placeIds.map(placeId => {
      const found = details[placeId];
      const place = found?.status === 'ready' ? found.place : null;
      return <li key={placeId} className="assistant-place">
        {tripId != null && windowId
          && <PickBox placeId={placeId} name={place?.name || labels.get(placeId) || 'this place'} picks={picks} />}
        {place ? <strong>{place.name}</strong>
          : loading ? <NameBar /> : <span>{labels.get(placeId)}</span>}
        {place?.address && <span>{place.address}</span>}
        {place && /^https:\/\//i.test(place.mapsUri || '')
          && <a href={place.mapsUri} target="_blank" rel="noreferrer">Open in Google Maps</a>}
        {place && <Credits attributions={place.attributions || []} />}
        {found?.status === 'failed' && <span role="alert">Details could not be loaded.</span>}
        {tripId != null && windowId
          && <PlacePlan tripId={tripId} windowId={windowId} startAt={startAt} startPlaceId={startPlaceId} timeZone={null}
            place={{ placeId, visitMinutes: minutes?.[placeId] }} onAdded={onPlanAdded} />}
        {!place && !loading && onShowDetails
          && <button type="button" disabled={found?.status === 'loading'} onClick={() => onShowDetails(placeId)}>
          {found?.status === 'loading' ? 'Loading…' : 'Show details'}</button>}
      </li>;
    })}</ul>
  </section>;
}

// A live card has its visit times; a reopened one has the visit length saved with the answer.
function pickedPlace(placeId, shown, message) {
  return shown.cards.find(card => card.place?.placeId === placeId)?.place ?? { placeId, visitMinutes: message.visitMinutes?.[placeId] };
}

function GroupPlaces({ shown, tripId, actorId }) {
  return <section className="assistant-places" aria-label="Places for everyone">
    <ProposedPlaces tripId={tripId} userId={actorId} places={shown.group.places} timeZone={shown.group.window.timeZone}
      windowStart={shown.group.window.localStart} />
  </section>;
}

function MessageText({ message, shown = NO_PLACES, tripId = null, actorId = null, conversationId = null, details = {}, loading = false, onShowDetails = null,
  onPlanAdded = null, onPlanChanged = null, conversationNames = null }) {
  const picks = usePicks();
  let content = message.content;
  let sources = [];
  if (message.role === 'ASSISTANT') {
    const split = content.lastIndexOf('\n\nSources: ');
    if (split >= 0) {
      const references = content.slice(split + 11).replace(/\.$/, '').split('; ');
      const known = references.filter(ref => ref === 'Your itinerary' ||
        /^Booking #\d+ — (current saved booking|original document #\d+, booking \d+|accepted review of document #\d+, booking \d+)$/.test(ref));
      content = content.slice(0, split);
      sources = [...new Set(known.map(ref => ref === 'Your itinerary' ? ref : ref.includes('accepted review') ? 'Accepted correction'
        : ref.includes('original document') ? 'Original document' : 'Saved booking'))];
    }
  }
  // Live cards carry the window they were found for; a reopened message has it saved with the answer.
  const live = shown.group != null || shown.cards.length > 0;
  const placesWindow = live
    ? { windowId: shown.windowId, startAt: shown.startAt, startPlaceId: shown.startPlaceId }
    : { windowId: message.placesWindowId, startAt: message.placesStartAt, startPlaceId: message.placesStartPlaceId };
  const savedIds = message.role === 'ASSISTANT' && !live ? message.placeIds || [] : [];
  // A schedule answer has no Explore window, so its unnamed stops are labelled like the itinerary's.
  const itineraryAnswer = !message.placesWindowId && !live;
  const labels = message.role === 'ASSISTANT'
    ? placeLabels(content, shownNames(shown), savedIds, details, loading, itineraryAnswer ? UNNAMED_STOP_LABEL : null) : null;
  return <><div className="assistant-message-text">{message.role === 'ASSISTANT'
    ? formattedMessageBlocks(content, labels) : <p>{content}</p>}</div>{sources.length > 0 &&
    <div className="assistant-sources" aria-label="Reply sources">{sources.map(source => <span key={source}>{source}</span>)}</div>}
    {message.role === 'ASSISTANT' && live && (shown.group
      ? <GroupPlaces shown={shown} tripId={tripId} actorId={actorId} />
      : <PlaceCards shown={shown} tripId={tripId} picks={picks} onPlanAdded={onPlanAdded} />)}
    {savedIds.length > 0 && !itineraryAnswer && (onShowDetails || loading || savedIds.some(id => details[id]?.status === 'ready'))
      && <SavedPlaces placeIds={savedIds} labels={labels} details={details} loading={loading}
        onShowDetails={onShowDetails} tripId={tripId} picks={picks} onPlanAdded={onPlanAdded} {...placesWindow}
        minutes={message.visitMinutes} />}
    {message.changes?.length > 0 && <AssistantChanges changes={message.changes} conversationId={conversationId}
      placeName={placeId => conversationNames?.get(placeId) ?? labels.get(placeId) ?? 'this place'}
      onPlanAdded={onPlanAdded} onPlanChanged={onPlanChanged} />}
    {picks.picked.length >= 2 && <PlanThese tripId={tripId} timeZone={shown.timeZone} {...placesWindow}
      places={picks.picked.map(id => pickedPlace(id, shown, message))} onAdded={onPlanAdded} />}</>;
}

export default function TravelAssistant({ tripId = null, isGroup = false, actorId, initialBookingId = null, conversationId = null, onPlanAdded = null,
  onPlanChanged = null }) {
  if (actorId == null) return <p>Sign in to use Ask AI.</p>;
  return <AssistantWorkspace key={`${actorId}:${tripId ?? ''}:${conversationId ?? ''}`} tripId={tripId} isGroup={isGroup} actorId={actorId}
    initialBookingId={initialBookingId} conversationId={conversationId} onPlanAdded={onPlanAdded} onPlanChanged={onPlanChanged} />;
}

function readActive(key) {
  try { return JSON.parse(localStorage.getItem(key)); } catch { return null; }
}
function saveActive(key, id) {
  try { localStorage.setItem(key, JSON.stringify({ conversationId: id })); } catch { /* Chat still works without storage. */ }
}

function AssistantWorkspace({ tripId, isGroup, actorId, initialBookingId, conversationId, onPlanAdded, onPlanChanged }) {
  const selectionKey = uiKey(actorId, 'assistant-active', tripId ?? '');
  const [selected, setSelected] = useState(() => {
    const saved = readActive(selectionKey);
    return saved ? saved.conversationId || null
      : conversationId || (tripId == null ? null : readUiSession(uiKey(actorId, 'assistant', tripId))?.conversationId) || null;
  });
  useEffect(() => { if (selected) saveActive(selectionKey, selected); }, [selectionKey, selected]);
  const [startingBooking] = useState(() => readActive(selectionKey) ? null : initialBookingId);
  const [generation, setGeneration] = useState(0);
  const [notice, setNotice] = useState('');
  function newChat(message = '') {
    saveActive(selectionKey, null); setSelected(null); setNotice(message); setGeneration(value => value + 1);
  }
  return <section className="travel-assistant" aria-label="AI travel assistant">
    {notice && <p className="assistant-notice" role="status">{notice}</p>}
    <Conversation key={generation} tripId={tripId} isGroup={isGroup} actorId={actorId} onPlanAdded={onPlanAdded} onPlanChanged={onPlanChanged}
      initialId={selected}
      initialBookingId={generation === 0 ? startingBooking : null}
      onSelected={id => { saveActive(selectionKey, id); setSelected(id); }}
      onNewChat={() => newChat()}
      onUnavailable={() => newChat('Your previous chat is no longer available. You can start a new one.')} />
  </section>;
}

const STAGE_POLL_MS = 500;

const FAILURE_MESSAGES = {
  MODEL_RATE_LIMITED: 'Ask AI is getting too many requests right now. Please try again in a minute.',
  MODEL_OUT_OF_CREDIT: 'Ask AI is unavailable right now because its AI service has run out of credit. Please try again later.',
};

function useAnswerStage(conversationRef, requestId, waiting) {
  const [stage, setStage] = useState('');
  useEffect(() => {
    setStage('');
    if (!waiting || !requestId) return undefined;
    let stopped = false; let busy = false;
    const controller = new AbortController();
    async function poll() {
      const conversationId = conversationRef.current;
      if (stopped || busy || !conversationId) return;
      busy = true;
      try {
        const result = await api.readStage(conversationId, requestId, controller.signal);
        if (!stopped) setStage(typeof result?.stage === 'string' ? result.stage : '');
      } catch { if (!stopped) setStage(''); }
      finally { busy = false; }
    }
    const timer = setInterval(poll, STAGE_POLL_MS);
    return () => { stopped = true; clearInterval(timer); controller.abort(); };
  }, [conversationRef, requestId, waiting]);
  return stage;
}

export function forgetSavedChat({ actorId, tripId, conversationId }) {
  try {
    if (conversationId) writeUiSession(uiKey(actorId, 'assistant-turn', conversationId), {});
    window.localStorage.setItem(uiKey(actorId, 'assistant-active', tripId ?? ''), JSON.stringify({ conversationId: null }));
    if (tripId != null) writeUiSession(uiKey(actorId, 'assistant', tripId), {});
  } catch {
  }
}

function Conversation({ tripId, isGroup, actorId, initialId, initialBookingId, onSelected, onNewChat, onUnavailable, onPlanAdded, onPlanChanged }) {
  const activeId = useRef(initialId);
  const [messages, setMessages] = useState([]);
  const [draft, setDraft] = useState('');
  const [everyone, setEveryone] = useState(false);
  const [loading, setLoading] = useState(!!initialId);
  const [hasMore, setHasMore] = useState(false);
  const [cursor, setCursor] = useState(0);
  const [error, setError] = useState('');
  const [unavailable, setUnavailable] = useState(false);
  const [pending, setPending] = useState(null);
  const [busy, setBusy] = useState(false);
  const [optimisticText, setOptimisticText] = useState('');
  const [failedText, setFailedText] = useState('');
  const [placeCards, setPlaceCards] = useState({});
  // Shown only under the reply that offered them.
  const [replyOptions, setReplyOptions] = useState(null);
  const [placeDetails, setPlaceDetails] = useState({});
  const requests = useRef(new Set());
  const namesAsked = useRef(new Set());
  const [namesDone, setNamesDone] = useState({});
  const timer = useRef(null);
  const inFlight = useRef(false);
  const pendingRef = useRef(null);
  const thread = useRef(null);
  const following = useRef(true);
  const stage = useAnswerStage(activeId, pending?.requestId, !!pending && pending.status !== 'unknown');

  function rememberPending(value) {
    pendingRef.current = value; setPending(value);
    if (activeId.current) writeUiSession(uiKey(actorId, 'assistant-turn', activeId.current), value ? { requestId: value.requestId } : {});
  }
  function applyTurn(result) {
    if (!result || !['RUNNING', 'COMPLETED', 'FAILED', 'INTERRUPTED'].includes(result.status) ||
        result.requestId !== pendingRef.current?.requestId) throw new Error('Unexpected reply state.');
    const incoming = mergeMessages([], [result.userMessage, result.assistantMessage].filter(Boolean));
    setMessages(previous => mergeMessages(previous, incoming));
    if (result.userMessage) setOptimisticText('');
    if (result.status === 'COMPLETED' && result.assistantMessage && result.options.length > 0)
      setReplyOptions({ sequence: result.assistantMessage.sequence, options: result.options });
    const group = result.group;
    if (result.status === 'COMPLETED' && result.assistantMessage && (group || result.places?.length > 0)) {
      const shown = {
        cards: result.places ?? [], timeZone: result.placesTimeZone, windowId: result.placesWindowId, startAt: result.placesStartAt,
        startPlaceId: result.placesStartPlaceId, group,
      };
      setPlaceCards(previous => ({ ...previous, [result.assistantMessage.sequence]: shown }));
    }
    if (result.status === 'RUNNING') {
      rememberPending({
        ...pendingRef.current, userPersisted: !!result.userMessage || pendingRef.current?.userPersisted, status: 'running',
      });
      timer.current = setTimeout(() => checkTurn(), 3000);
    } else {
      clearTimeout(timer.current); setOptimisticText('');
      if (result.status !== 'COMPLETED') {
        setFailedText(result.userMessage?.content || pendingRef.current?.content || '');
        setError(result.status === 'INTERRUPTED' ? 'That reply was interrupted. You can send a new message when ready.'
          : FAILURE_MESSAGES[result.errorCode] || 'Ask AI couldn’t finish that reply. You can send a new message when ready.');
      } else { setError(''); setFailedText(''); }
      rememberPending(null);
    }
  }
  async function checkTurn() {
    const saved = pendingRef.current;
    if (!saved || inFlight.current) return;
    clearTimeout(timer.current); inFlight.current = true; setBusy(true); setError('');
    const controller = new AbortController(); requests.current.add(controller);
    try {
      const result = await api.readTurn(activeId.current, saved.requestId, controller.signal);
      if (!controller.signal.aborted) applyTurn(result);
    } catch (failure) {
      if (!controller.signal.aborted) {
        if ([401, 403, 410].includes(failure.status)) { onUnavailable(); return; }
        if (failure.status === 404) {
          try { await api.readConversation(activeId.current, 0, controller.signal); }
          catch (check) { if (!controller.signal.aborted && [401, 403, 404, 410].includes(check.status)) { onUnavailable(); return; } }
          if (controller.signal.aborted) return;
        }
        rememberPending({ ...saved, status: 'unknown' }); setError(errorMessage(failure));
      }
    } finally { requests.current.delete(controller); inFlight.current = false; if (!controller.signal.aborted) setBusy(false); }
  }
  async function loadMessages(afterSequence = 0) {
    const controller = new AbortController(); requests.current.add(controller); setLoading(true);
    try {
      const result = await api.readConversation(activeId.current, afterSequence, controller.signal);
      if (controller.signal.aborted) return;
      if (result?.conversation?.id !== activeId.current || !Array.isArray(result.messages) ||
          !Number.isInteger(result.nextAfterSequence) || (result.hasMore && result.nextAfterSequence <= afterSequence)) {
        throw new Error('Invalid conversation history.');
      }
      const incoming = mergeMessages([], result.messages);
      setMessages(previous => mergeMessages(afterSequence === 0 ? [] : previous, incoming));
      setCursor(result.nextAfterSequence); setHasMore(result.hasMore === true); setUnavailable(false); setError('');
      if (afterSequence === 0) {
        const requestId = result.conversation.activeTurnId || readUiSession(uiKey(actorId, 'assistant-turn', activeId.current))?.requestId;
        if (requestId) { rememberPending({ requestId, status: 'running' }); checkTurn(); }
      }
    } catch (failure) {
      if (!controller.signal.aborted) {
        if ([401, 403, 404, 410].includes(failure.status)) { onUnavailable(); return; }
        setError(errorMessage(failure));
        if (afterSequence === 0) { setMessages([]); setUnavailable(true); }
      }
    } finally { requests.current.delete(controller); if (!controller.signal.aborted) setLoading(false); }
  }
  useEffect(() => {
    if (activeId.current) loadMessages();
    return () => { clearTimeout(timer.current); for (const controller of requests.current) controller.abort(); };
  }, []);
  // A reopened chat has place IDs but no live cards, so each such message asks the server for names once.
  // Ids a live card already names (such as Explore cards) need no lookup; saved ids from the itinerary do.
  const hasUnnamedId = message => {
    const shown = placeCards[message.sequence];
    const named = new Set(shown ? shownNames(shown).keys() : []);
    return message.placeIds?.some(id => !named.has(id));
  };
  const namesPending = message => message.role === 'ASSISTANT' && !namesDone[message.sequence] && hasUnnamedId(message);
  useEffect(() => {
    for (const message of messages) {
      if (!namesPending(message) || namesAsked.current.has(message.sequence)) continue;
      namesAsked.current.add(message.sequence); loadPlaceNames(message.sequence);
    }
  }, [messages, placeCards]);
  useEffect(() => {
    if (thread.current && following.current && !hasMore) thread.current.scrollTop = thread.current.scrollHeight;
  }, [messages, optimisticText, hasMore]);

  function send(retry = false) { return submit(draft, retry, !retry); }

  function sendOption(label) { return submit(label); }

  async function submit(text, retry = false, clearDraft = false) {
    if (inFlight.current || loading || unavailable || (pendingRef.current && !retry)) return;
    const submission = retry ? pendingRef.current : {
      requestId: crypto.randomUUID(), content: text.trim(), selectedTripId: tripId, timeZone: deviceTimeZone(), everyone: isGroup && everyone,
      status: 'sending',
    };
    if (!submission?.content) return;
    inFlight.current = true; setBusy(true); setError(''); setFailedText(''); setReplyOptions(null);
    rememberPending({ ...submission, status: 'sending' }); setOptimisticText(submission.userPersisted ? '' : submission.content);
    if (clearDraft) setDraft('');
    const controller = new AbortController(); requests.current.add(controller);
    following.current = true;
    try {
      if (!activeId.current) {
        const created = await api.createConversation(tripId, initialBookingId, controller.signal);
        if (controller.signal.aborted) return;
        if (typeof created?.id !== 'string') throw new Error('Invalid conversation.');
        activeId.current = created.id; onSelected(created.id);
        rememberPending({ ...submission, status: 'sending' });
      }
      const { selectedTripId, timeZone, everyone: forEveryone } = submission;
      const result = await api.submitMessage(activeId.current, submission.requestId, submission.content, controller.signal,
        { selectedTripId, timeZone, everyone: forEveryone });
      if (!controller.signal.aborted) applyTurn(result);
    } catch (failure) {
      if (!controller.signal.aborted) {
        if (failure.status === 400) {
          rememberPending(null); setOptimisticText(''); setDraft(submission.content); setError(errorMessage(failure));
          return;
        }
        if ([401, 403, 404, 410].includes(failure.status)) { onUnavailable(); return; }
        if (!activeId.current) {
          rememberPending(null); setOptimisticText(''); setDraft(submission.content);
          setError('We couldn’t start a chat. Please try again.');
          return;
        }
        // Retrying this submission keeps its ID, even if the first response was lost.
        rememberPending({ ...submission, status: 'unknown' }); setError(errorMessage(failure));
      }
    } finally { requests.current.delete(controller); inFlight.current = false; if (!controller.signal.aborted) setBusy(false); }
  }

  async function loadPlaceNames(sequence) {
    const controller = new AbortController(); requests.current.add(controller);
    try {
      const found = await api.readMessagePlaces(activeId.current, sequence, controller.signal);
      if (controller.signal.aborted || !Array.isArray(found)) return;
      const ready = found.map(place => [place.placeId, { status: 'ready', place }]);
      setPlaceDetails(previous => ({ ...previous, ...Object.fromEntries(ready) }));
    } catch { /* The "Suggested place" labels stay. */ }
    finally {
      requests.current.delete(controller);
      if (!controller.signal.aborted) setNamesDone(previous => ({ ...previous, [sequence]: true }));
    }
  }

  async function showPlaceDetails(placeId) {
    setPlaceDetails(previous => ({ ...previous, [placeId]: { status: 'loading' } }));
    try {
      const place = await api.readPlace(tripId, actorId, placeId);
      if (place?.id !== placeId) throw new Error('Unexpected place');
      setPlaceDetails(previous => ({ ...previous, [placeId]: { status: 'ready', place } }));
    } catch {
      setPlaceDetails(previous => ({ ...previous, [placeId]: { status: 'failed' } }));
    }
  }

  function startNewChat() {
    requests.current.forEach(controller => controller.abort());
    forgetSavedChat({ actorId, tripId, conversationId: activeId.current });
    setReplyOptions(null);
    pendingRef.current = null; setPending(null); setFailedText('');
    onNewChat();
  }

  const conversationNames = namesInChat(placeCards, placeDetails);

  return <div className="assistant-chat">
    <header><div><p className="assistant-caption">Ask about your bookings, or find places for your free time.</p></div>
      <button type="button" className="assistant-new" onClick={startNewChat}>New chat</button></header>
    <div className="assistant-thread" ref={thread} onScroll={() => {
      const node = thread.current; following.current = node.scrollHeight - node.scrollTop - node.clientHeight < 60;
    }} role="log" aria-label="Conversation messages" aria-live="polite" aria-relevant="additions text">
      {messages.map(message => <article key={message.sequence}
        className={`assistant-message ${message.role === 'USER' ? 'from-user' : 'from-ai'}`}>
        <span className="assistant-speaker">{message.role === 'USER' ? 'You' : 'Ask AI'}</span>
        <MessageText message={message} shown={placeCards[message.sequence]} tripId={tripId} actorId={actorId} conversationId={activeId.current} details={placeDetails}
          conversationNames={conversationNames} loading={namesPending(message)}
          onShowDetails={tripId == null ? null : showPlaceDetails} onPlanAdded={onPlanAdded} onPlanChanged={onPlanChanged} /></article>)}
      {optimisticText && <article className="assistant-message from-user">
        <span className="assistant-speaker">You · sending</span><div className="assistant-message-text">{optimisticText}</div></article>}
      {replyOptions && replyOptions.sequence === messages.at(-1)?.sequence && <div className="assistant-options">
        {replyOptions.options.map(option => {
          const label = activityLabel(option);
          return <button key={option} type="button" className="assistant-new"
            disabled={loading || busy || !!pending || unavailable} onClick={() => sendOption(label)}>{label}</button>;
        })}</div>}
      {loading && <p role="status">Loading messages…</p>}
      {hasMore && <button type="button" disabled={loading} onClick={() => loadMessages(cursor)}>Load next messages</button>}
      {!loading && !messages.length && !optimisticText && !unavailable && <div className="assistant-welcome">
        <h3>How can I help with your trip?</h3>
        <p className="assistant-caption">Ask about your saved bookings, or ask for places to visit in your free time.</p></div>}
      {pending && <p role="status">{pending.status === 'unknown' ? 'Reply status is unknown.'
        : `${stage || 'Thinking'}…`}</p>}
    </div>
    {error && <div role="alert" className="assistant-error"><p>{error}</p>
      {unavailable && <button type="button" disabled={loading} onClick={() => loadMessages()}>Reload conversation</button>}
      {pending && <button type="button" disabled={busy} onClick={checkTurn}>Check reply status</button>}
      {pending?.status === 'unknown' && pending.content && !unavailable &&
        <button type="button" disabled={busy} onClick={() => send(true)}>Retry same message</button>}
      {failedText && <button type="button" onClick={() => { setDraft(failedText); setFailedText(''); }}>Use message as draft</button>}
    </div>}
    <form className="assistant-composer" onSubmit={event => { event.preventDefault(); send(); }}>
      <label htmlFor="assistant-message">Message Ask AI</label>
      <textarea id="assistant-message" rows={3} maxLength={16000} value={draft} disabled={unavailable}
        placeholder="Ask about your bookings or free time..." onChange={event => setDraft(event.target.value)} onKeyDown={event => {
          if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) { event.preventDefault(); send(); }
        }} />
      <button type="submit" disabled={loading || busy || !!pending || unavailable || !draft.trim()}>Send message</button>
      {isGroup && <fieldset className="explore-endpoint-options">
        <legend>For</legend>
        <label><input type="radio" name="assistant-audience" checked={!everyone} onChange={() => setEveryone(false)} />Just me</label>
        <label><input type="radio" name="assistant-audience" checked={everyone} onChange={() => setEveryone(true)} />Everyone</label>
      </fieldset>}
    </form>
  </div>;
}
