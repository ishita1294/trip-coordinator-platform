import { useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { readResponse } from '../api/travelDocumentsApi.js';

/**
 * Group trips are not built yet, so the choice is hidden. The group code path stays in place: switch this on
 * when the group screens arrive and the "Travel party" choice reappears.
 */
export const GROUP_TRIPS_ENABLED = false;

/**
 * A small "Create a trip" form that folds away. It asks for a name and dates, creates the trip, then closes
 * and clears itself so the next visit starts fresh. Browser name suggestions are switched off for the name box.
 */
export default function CreateTrip({ onCreated }) {
  const [error,setError]=useState('');const [busy,setBusy]=useState(false);const folder=useRef(null);
  async function submit(event) {
    event.preventDefault();setBusy(true);setError('');
    const formElement=event.currentTarget;
    const form=new FormData(formElement);
    try {
      const trip=await readResponse(await apiFetch('/api/trips',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({name:form.get('name'),startDate:form.get('startDate'),endDate:form.get('endDate'),
          tripType:GROUP_TRIPS_ENABLED?form.get('tripType'):'SOLO'})}), 'Unable to create trip.');
      formElement.reset();if(folder.current)folder.current.open=false;
      onCreated(trip);
    } catch(failure){setError(failure.message);}finally{setBusy(false);}
  }
  return <details className="create-trip" ref={folder}>
    <summary>Create a trip</summary><form onSubmit={submit}>
    <label>Trip name <input name="name" required maxLength={255} autoComplete="off"/></label>
    <label>Start date <input type="date" name="startDate" required/></label>
    <label>End date <input type="date" name="endDate" required/></label>
    {GROUP_TRIPS_ENABLED && <label>Travel party <select name="tripType"><option value="SOLO">Personal trip</option><option value="GROUP">Group trip</option></select></label>}
    <button disabled={busy}>{busy?'Creating…':'Create trip'}</button>{error&&<p role="alert">{error}</p>}
  </form></details>;
}
