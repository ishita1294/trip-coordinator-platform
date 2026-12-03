import { useEffect, useState } from 'react';
import { markRead, readNotifications, readUnreadCount } from '../api/notificationsApi.js';

const REFRESH_MS = 2 * 60 * 1000;

function timeAgo(isoTime, now = Date.now()) {
  const minutes = Math.floor((now - Date.parse(isoTime)) / 60000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 60 * 24) return `${Math.floor(minutes / 60)} h ago`;
  return `${Math.floor(minutes / (60 * 24))} d ago`;
}

export default function NotificationBell({ onOpen }) {
  const [count, setCount] = useState(0);
  const [open, setOpen] = useState(false);
  const [items, setItems] = useState([]);
  const [error, setError] = useState('');

  useEffect(() => {
    const refresh = () => readUnreadCount().then(setCount).catch(() => {});
    refresh();
    const timer = setInterval(refresh, REFRESH_MS);
    window.addEventListener('focus', refresh);
    return () => {
      clearInterval(timer);
      window.removeEventListener('focus', refresh);
    };
  }, []);

  async function openPanel() {
    setOpen(true);
    setError('');
    try {
      setItems(await readNotifications());
    } catch (problem) {
      setError(problem.message);
    }
  }

  useEffect(() => {
    if (window.location.hash !== '#notifications') return;
    history.replaceState(null, '', window.location.pathname + window.location.search);
    openPanel();
  }, []);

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

  return <span className="notification-bell">
    <button type="button" aria-label={`Notifications, ${count} unread`} aria-expanded={open} onClick={toggle}>
      Notifications{count > 0 && <strong className="notification-count"> {count}</strong>}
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
