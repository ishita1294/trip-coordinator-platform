import { useEffect, useRef, useState } from 'react';
import {
  markAllRead, markRead, readActions, readNotifications, readSummary, readUnreadCount,
} from '../api/notificationsApi.js';

const REFRESH_MS = 2 * 60 * 1000;
const TABS = { all: 'All', mentions: '@mentions', actions: 'Actions' };
const EMPTY_TEXT = { all: 'No notifications.', mentions: 'No mentions.', actions: 'Nothing is waiting on you.' };

function timeAgo(isoTime, now = Date.now()) {
  const minutes = Math.floor((now - Date.parse(isoTime)) / 60000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 60 * 24) return `${Math.floor(minutes / 60)} h ago`;
  return `${Math.floor(minutes / (60 * 24))} d ago`;
}

export default function NotificationBell({ onOpen, refreshKey = 0 }) {
  const [count, setCount] = useState(0);
  const [open, setOpen] = useState(false);
  const [tab, setTab] = useState('all');
  const [lists, setLists] = useState({ all: [], mentions: [], actions: [] });
  const [summary, setSummary] = useState(null);
  const [error, setError] = useState('');
  const bell = useRef(null);

  const refreshCount = () => readUnreadCount().then(setCount).catch(() => {});

  useEffect(() => {
    refreshCount();
    const timer = setInterval(refreshCount, REFRESH_MS);
    window.addEventListener('focus', refreshCount);
    return () => {
      clearInterval(timer);
      window.removeEventListener('focus', refreshCount);
    };
  }, []);

  async function loadList(name) {
    try {
      const items = name === 'actions' ? await readActions() : await readNotifications(name);
      setLists(current => ({ ...current, [name]: items }));
    } catch (problem) {
      setError(problem.message);
    }
  }

  // The actions are always loaded too, for the number on their tab.
  async function loadPanel(name) {
    setError('');
    const names = name === 'actions' ? ['actions'] : [name, 'actions'];
    await Promise.all(names.map(loadList));
  }

  async function openPanel() {
    setOpen(true);
    setSummary(null);
    // Not awaited: the AI can take a few seconds and the lists shouldn't wait for it.
    // The summary is optional, so a failure just leaves it out.
    readSummary().then(setSummary, () => {});
    await loadPanel(tab);
  }

  function showTab(name) {
    setTab(name);
    loadPanel(name);
  }

  // The app bumps refreshKey when something that may have added a notification has just happened.
  useEffect(() => {
    if (refreshKey === 0) return;
    refreshCount();
    if (open) loadPanel(tab);
  }, [refreshKey]);

  useEffect(() => {
    if (window.location.hash !== '#notifications') return;
    history.replaceState(null, '', window.location.pathname + window.location.search);
    openPanel();
  }, []);

  useEffect(() => {
    if (!open) return undefined;
    const closeOutside = event => {
      if (!bell.current?.contains(event.target)) setOpen(false);
    };
    const closeOnEscape = event => {
      if (event.key === 'Escape') setOpen(false);
    };
    document.addEventListener('mousedown', closeOutside);
    document.addEventListener('keydown', closeOnEscape);
    return () => {
      document.removeEventListener('mousedown', closeOutside);
      document.removeEventListener('keydown', closeOnEscape);
    };
  }, [open]);

  function toggle() {
    if (open) setOpen(false);
    else openPanel();
  }

  async function openNotification(item) {
    try {
      if (!item.readAt) {
        await markRead(item.id);
        const read = other => (other.id === item.id ? { ...other, readAt: new Date().toISOString() } : other);
        setLists(current => ({ ...current, all: current.all.map(read), mentions: current.mentions.map(read) }));
        setCount(current => Math.max(0, current - 1));
      }
      setOpen(false);
      onOpen(item);
    } catch (problem) {
      setError(problem.message);
    }
  }

  function openAction(action) {
    setOpen(false);
    onOpen(action);
  }

  async function readAll() {
    try {
      await markAllRead(tab);
      if (tab === 'all') setSummary(null);
      await loadPanel(tab);
      refreshCount();
    } catch (problem) {
      setError(problem.message);
    }
  }

  const items = lists[tab];
  const waiting = lists.actions.length;

  return <span className="notification-bell" ref={bell}>
    <button type="button" className="notification-button" title="Notifications" aria-label={`Notifications, ${count} unread`}
      aria-expanded={open} onClick={toggle}>
      <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"
        strokeLinejoin="round" aria-hidden="true">
        <path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
        <path d="M13.7 21a2 2 0 0 1-3.4 0" />
      </svg>
      {count > 0 && <span className="notification-count" aria-hidden="true">{count}</span>}
    </button>
    {open && <div className="notification-panel">
      {summary && <p className="notification-summary"><strong>AI catch-up:</strong> {summary}</p>}
      <div className="notification-tabs">
        {Object.entries(TABS).map(([name, label]) => <button key={name} type="button" aria-pressed={tab === name}
          onClick={() => showTab(name)}>
          {label}{name === 'actions' && waiting > 0 && <span className="notification-waiting">{waiting}</span>}
        </button>)}
        {tab !== 'actions' && count > 0 &&
          <button type="button" className="link-button notification-read-all" onClick={readAll}>Mark all read</button>}
      </div>
      {error && <p role="alert">{error}</p>}
      {!error && items.length === 0 && <p>{EMPTY_TEXT[tab]}</p>}
      <ul>
        {tab === 'actions'
          ? items.map((action, index) => <li key={`${action.link}:${index}`}>
            <button type="button" className="notification-action" onClick={() => openAction(action)}>
              <span className="notification-title">{action.title}</span>
              <span className="item-chevron" aria-hidden="true">›</span>
            </button>
          </li>)
          : items.map(item => <li key={item.id}>
            <button type="button" className={item.readAt ? 'notification-read' : 'notification-unread'}
              onClick={() => openNotification(item)}>
              <span className="notification-title">{item.title}</span>
              {item.body && <span className="notification-body">{item.body}</span>}
              <small>{timeAgo(item.shownAt)}</small>
            </button>
          </li>)}
      </ul>
    </div>}
  </span>;
}
