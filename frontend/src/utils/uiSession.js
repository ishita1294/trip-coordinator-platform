// Clear only disposable UI choices, never OIDC state, saved preferences or domain data.
export function clearUiSession() {
  try {for(const key of Object.keys(window.sessionStorage))if(key.startsWith('travel-ui:'))window.sessionStorage.removeItem(key);
  }catch{/* Storage may be unavailable. */}
}
export function synchronizeUiPrincipal(identity) {
  if(!identity){clearUiSession();return;}
  try {
    const previous=window.sessionStorage.getItem('travel-ui:principal');
    if(previous && previous!==identity)clearUiSession();
    window.sessionStorage.setItem('travel-ui:principal',identity);
  }catch{/* Membership validation and actor-scoped keys remain authoritative. */}
}
// Tab-scoped UI preferences only. Never store tokens, booking records or planning results here.
export const uiKey=(actorId,section,tripId='')=>actorId==null?null:`travel-ui:v1:${actorId}:${section}:${tripId}`;
export function readUiSession(key) {
  if(!key)return null;
  try {const value=JSON.parse(window.sessionStorage.getItem(key));return value && typeof value==='object'
    && !Array.isArray(value)?value:null;}catch{return null;}
}
export function writeUiSession(key,value) {
  if(!key)return;
  try {window.sessionStorage.setItem(key,JSON.stringify(value));}catch{/* UI remains usable when tab storage is unavailable. */}
}
// Compare canonical calendar boundaries, not the effective start clipped to NOW.
// This is a selection fingerprint, never reusable schedule or authorization evidence.
export function windowSelectionContext(window) {
  if(!window)return null;
  const next=Object.prototype.hasOwnProperty.call(window,'constrainingCommitment')?window.constrainingCommitment:window.after;
  return JSON.stringify([window.id,window.localEarliestStart,window.latestEnd,window.timeZone,
    window.before?.itineraryItemId,window.before?.end,window.before?.endingEvidence?.version,
    next?.itineraryItemId,next?.start,next?.requiredArrivalAt,window.localDate]);
}

export function matchesWindowSelectionContext(saved,window) {
  if(!window)return false;
  const current=windowSelectionContext(window);
  if(saved.windowContext===current)return true;
  // Existing v1 preferences stored the moving effective start. Retain them only when
  // day, IDs and fixed boundaries still agree; the caller also requires the same server revision.
  try {
    const prior=JSON.parse(saved.windowContext),next=JSON.parse(current);
    return Array.isArray(prior) && prior.length===10 && saved.selectedDay===window.localDate
      && Number.isFinite(Date.parse(prior[1])) && Date.parse(window.earliestStart)>=Date.parse(prior[1])
      && JSON.stringify([prior[0],...prior.slice(2)])===JSON.stringify([next[0],...next.slice(2,10)]);
  } catch {return false;}
}
