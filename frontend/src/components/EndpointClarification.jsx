/** Initial, user-reported facts only. No provider observations or source-verification claim. */
/** When the document offered more than one possible ending (hasChoices), the button says plainly that the traveller picks one. */
export default function EndpointClarification({ index,meeting,value,onChange,disabled,hasChoices=false }) {
  if(!value)return <button type="button" disabled={disabled} onClick={()=>onChange({choice:'UNKNOWN',location:null,accepted:false})}>{hasChoices?'Choose which one — ending location':'Clarify ending location'} · Booking {index+1}</button>;
  const update=patch=>onChange({...value,...patch,accepted:false});
  return <fieldset disabled={disabled}>
    <legend>User-reported ending location · Booking {index+1}</legend>
    <p>The extraction does not establish an endpoint. This is your report, not source verification or geographic verification. It will not change the original extraction.</p>
    <label>Ending-location clarification<select aria-label={`Ending-location clarification · Booking ${index+1}`} value={value.choice} onChange={e=>update({choice:e.target.value,location:null})}>
      <option value="UNKNOWN">Unknown / not confirmed</option><option value="SAME_AS_MEETING_POINT" disabled={!meeting?.name && !meeting?.address}>Same as booking meeting point</option><option value="LOCATION">Different location</option>
    </select></label>
    {value.choice==='SAME_AS_MEETING_POINT' && <p>{[meeting?.name,meeting?.address].filter(Boolean).join(' — ')}</p>}
    {value.choice==='LOCATION' && ['name','address'].map(field=><label key={field}>Reported ending {field}<input aria-label={`Reported ending ${field} · Booking ${index+1}`} value={value.location?.[field] || ''} onChange={e=>update({location:{...value.location,[field]:e.target.value}})}/></label>)}
    <label><input type="checkbox" aria-label={`Accept user report · Booking ${index+1}`} checked={value.accepted} disabled={value.choice==='LOCATION' && !value.location?.name?.trim() && !value.location?.address?.trim()} onChange={e=>onChange({...value,accepted:e.target.checked})}/>Save this as my report, not document-verified information</label>
    <button type="button" onClick={()=>onChange(null)}>Remove clarification · Booking {index+1}</button>
    <p>Routing remains unverified until the existing geographic resolution workflow establishes identity and travel evidence.</p>
  </fieldset>;
}
