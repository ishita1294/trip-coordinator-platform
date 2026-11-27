import { useRef, useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';
import { readResponse } from '../api/travelDocumentsApi.js';
import TripNotesField from './TripNotesField.jsx';

/**
 * Group trips are not built yet, so the choice is hidden. The group code path stays in place: switch this on
 * when the group screens arrive and the "Travel party" choice reappears.
 */
export const GROUP_TRIPS_ENABLED = false;

export default function CreateTrip({ onCreated, onOpenChange }) {
  const [error,setError]=useState('');const [notes,setNotes]=useState('');const [busy,setBusy]=useState(false);
    const [open,setOpen]=useState(false);
  const formRef=useRef(null);
  function changeOpen(value){setOpen(value);if(onOpenChange)onOpenChange(value);}
  function cancel(){if(formRef.current)formRef.current.reset();setNotes('');setError('');changeOpen(false);}
  async function submit(event) {
    event.preventDefault();setBusy(true);setError('');
    const formElement=event.currentTarget;
    const form=new FormData(formElement);
    try {
      const trip=await readResponse(await apiFetch('/api/trips',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({name:form.get('name'),startDate:form.get('startDate'),endDate:form.get('endDate'),
          tripType:GROUP_TRIPS_ENABLED?form.get('tripType'):'SOLO',tripNotes:notes.trim()||null})}), 'Unable to create trip.');
      formElement.reset();setNotes('');changeOpen(false);
      onCreated(trip);
    } catch(failure){setError(failure.message);}finally{setBusy(false);}
  }
  return <details className="create-trip" open={open}>
    <summary onClick={event=>{event.preventDefault();if(open)cancel();else changeOpen(true);}}>Create a trip</summary>
      <form onSubmit={submit} ref={formRef}>
    <label>Trip name <input name="name" required maxLength={255} autoComplete="off"/></label>
    <label>Start date <input type="date" name="startDate" required/></label>
    <label>End date <input type="date" name="endDate" required/></label>
    {GROUP_TRIPS_ENABLED
      && <label>Travel party <select name="tripType"><option value="SOLO">Personal trip</option><option value="GROUP">Group trip</option>
      </select></label>}
    <TripNotesField name="tripNotes" value={notes} onChange={setNotes}/>
    <button disabled={busy}>{busy?'Creating…':'Create trip'}</button>
    <button type="button" disabled={busy} onClick={cancel}>Cancel</button>{error&&<p role="alert">{error}</p>}
  </form></details>;
}
