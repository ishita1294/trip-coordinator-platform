import { useEffect, useState } from 'react';
import { isSubscribed, pushSupported, readPublicKey, subscribe, unsubscribe } from '../api/pushApi.js';

export default function PushToggle() {
  const [state, setState] = useState('hidden');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');

  useEffect(() => {
    if (!pushSupported()) return undefined;
    let active = true;
    Promise.all([readPublicKey(), isSubscribed()]).then(([publicKey, subscribed]) => {
      if (active && publicKey) setState(subscribed ? 'on' : 'off');
    }).catch(() => {});
    return () => { active = false; };
  }, []);

  async function toggle() {
    setBusy(true);
    setMessage('');
    try {
      if (state === 'on') {
        await unsubscribe();
        setState('off');
      } else if (await subscribe()) {
        setState('on');
      } else {
        setMessage('Notifications are blocked in this browser.');
      }
    } catch (problem) {
      setMessage(problem.message);
    } finally {
      setBusy(false);
    }
  }

  if (state === 'hidden') return null;
  return <>
    {message && <span role="alert">{message}</span>}
    <button type="button" disabled={busy} onClick={toggle}>{state === 'on' ? 'Turn off' : 'Turn on notifications'}</button>
  </>;
}
