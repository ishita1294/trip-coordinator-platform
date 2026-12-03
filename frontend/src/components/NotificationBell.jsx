import { useEffect, useRef, useState } from 'react';
import { markRead, readNotifications, readUnreadCount } from '../api/notificationsApi.js';

const REFRESH_MS = 2 * 60 * 1000;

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
  const [items, setItems] = useState([]);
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

  async function loadItems() {
    setError('');
    try {
      setItems(await readNotifications());
    } catch (problem) {
      setError(problem.message);
    }
  }

  async function openPanel() {
    setOpen(true);
    await loadItems();
  }

  // The app bumps refreshKey when something that may have added a notification has just happened.
  useEffect(() => {
    if (refreshKey === 0) return;
    refreshCount();
    if (open) loadItems();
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
        setItems(current => current.map(other => (other.id === item.id ? { ...other, readAt: new Date().toISOString() } : other)));
        setCount(current => Math.max(0, current - 1));
      }
      setOpen(false);
      onOpen(item);
    } catch (problem) {
      setError(problem.message);
    }
  }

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
      {error && <p role="alert">{error}</p>}
      {!error && items.length === 0 && <p>No notifications.</p>}
      <ul>
        {items.map(item => <li key={item.id}>
          <button type="button" className={item.readAt ? 'notification-read' : 'notification-unread'}
            onClick={() => openNotification(item)}>
            <span>{item.title}</span>
            {item.body && <span>{item.body}</span>}
            <small>{timeAgo(item.shownAt)}</small>
          </button>
        </li>)}
      </ul>
    </div>}
  </span>;
}
