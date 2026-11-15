/**
 * Lets the traveller say where an activity ends when the document does not. It is their own answer, not something checked
 * against the document, and it never changes what the document said.
 */
/** When the document offered more than one possible ending (hasChoices), the button says plainly that the traveller picks one. */
export default function EndpointClarification({ index,meeting,value,onChange,disabled,hasChoices=false }) {
  if(!value)return <button type="button" disabled={disabled} onClick={()=>onChange({choice:'UNKNOWN',location:null,accepted:false})}>{hasChoices?'Choose where it ends':'Say where it ends'} · Booking {index+1}</button>;
  const update=patch=>onChange({...value,...patch,accepted:false});
  return <fieldset disabled={disabled}>
    <legend>Where it ends · Booking {index+1}</legend>
    <p>The document does not say where this activity ends. Tell us if you know. This is your own answer; it is not checked against the document and does not change it.</p>
    <label>Where does it end?<select aria-label={`Where does it end · Booking ${index+1}`} value={value.choice} onChange={e=>update({choice:e.target.value,location:null})}>
      <option value="UNKNOWN">I do not know</option><option value="SAME_AS_MEETING_POINT" disabled={!meeting?.name && !meeting?.address}>{meeting?.name ? `Same as ${meeting.name}` : 'Same as the meeting point'}</option><option value="LOCATION">Somewhere else</option>
    </select></label>
    {value.choice==='SAME_AS_MEETING_POINT' && <p>{[meeting?.name,meeting?.address].filter(Boolean).join(' — ')}</p>}
    {value.choice==='LOCATION' && ['name','address'].map(field=><label key={field}>Reported ending {field}<input aria-label={`Reported ending ${field} · Booking ${index+1}`} value={value.location?.[field] || ''} onChange={e=>update({location:{...value.location,[field]:e.target.value}})}/></label>)}
    <label><input type="checkbox" aria-label={`Accept user report · Booking ${index+1}`} checked={value.accepted} disabled={value.choice==='LOCATION' && !value.location?.name?.trim() && !value.location?.address?.trim()} onChange={e=>onChange({...value,accepted:e.target.checked})}/>Save this as my report, not document-verified information</label>
    <button type="button" onClick={()=>onChange(null)}>Remove clarification · Booking {index+1}</button>
    <p>We still need to find this place on the map before we can work out travel times.</p>
  </fieldset>;
}
