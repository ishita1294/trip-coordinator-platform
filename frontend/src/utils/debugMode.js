const DEBUG_KEY = 'tcp.developerDetails';

/**
 * True when the developer details are switched on, for example by running localStorage.setItem('tcp.developerDetails', 'on') in the
 * browser console. Why: raw search notes, classifications and category names help us debug but only confuse travellers.
 */
export function debugOn() {
  try {
    return window.localStorage.getItem(DEBUG_KEY) === 'on';
  } catch {
    return false;
  }
}
