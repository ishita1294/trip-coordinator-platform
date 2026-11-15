import { friendlyDateText } from '../utils/dateFormat.js';
const labels={name:'Activity / tour',provider:'Provider',bookingReference:'Booking reference',start:'Activity start',end:'Documented end',
  timezone:'Time zone',durationMinutes:'Length (minutes)',requiredArrival:'Required arrival',arrivalLeadMinutes:'How early to arrive (minutes)',
  meetingPoint:'Meeting / entry point',endingPoint:'Documented ending location',instructions:'Instructions'};
const summaryFields=['name','bookingReference','provider','start','end','timezone','meetingPoint','endingPoint','requiredArrival'];
const statusLabels={CLEAR:'Clear AI interpretation',MISSING:'Not established',AMBIGUOUS:'Ambiguous',CONFLICTING:'Conflicting statements'};
const roleLabels={REQUIREMENT:'Requirement',RESTRICTION:'Restriction',OPTION:'Optional action or benefit',POLICY:'Policy',NOTICE:'Informational notice',METADATA:'Document metadata',OTHER:'Other material information'};
const modalityLabels={REQUIRED:'Mandatory',PROHIBITED:'Prohibited',PERMITTED:'Permitted',NOT_APPLICABLE:'No obligation asserted'};
function detailValue(detail){
  if(detail.type==='TEXT')return detail.text;
  if(detail.type==='BOOLEAN')return detail.booleanValue?'Yes':'No';
  if(detail.type==='QUANTITY')return `${detail.quantity} ${detail.unit}`;
  if(detail.type==='DATE')return friendlyDateText(detail.date);
  return semanticValue(detail.localDateTime);
}
function semanticValue(value){
  if(value==null)return 'Not established';
  if(typeof value!=='object')return String(value);
  if('relation' in value){
    const boundary=(b)=>`${semanticValue(b.moment)} (${b.inclusive?'inclusive — boundary allowed':'exclusive — boundary not allowed'})`;
    return `${value.relation} · ${value.lower?`Lower: ${boundary(value.lower)}`:''}${value.upper?` Upper: ${boundary(value.upper)}`:''} · ${value.conditionality}${value.trigger?` — when: ${value.trigger}`:''}`;
  }
  if('bookingIndex' in value)return `Booking ${value.bookingIndex+1}${value.bookingReference?` · ${value.bookingReference}`:''}`;
  if('date' in value || 'time' in value)return [friendlyDateText(value.date) || 'Date not established',friendlyDateText(value.time) || 'Time not established'].join(' · ');
  if('meaning' in value)return `${{SAME_AS_MEETING_POINT:'Same as booking meeting point',DIFFERENT_LOCATION:'Different location',UNKNOWN:'Unknown / not confirmed'}[value.meaning]}${value.location?`: ${semanticValue(value.location)}`:''}`;
  if('semantics' in value)return `${value.kind.replaceAll('_',' ').toLowerCase()} · ${semanticValue(value.semantics)}${value.minimumAgeYears!=null?` · minimum age: ${value.minimumAgeYears}`:''}${value.noticeMinutes!=null?` · notice: ${value.noticeMinutes} minutes`:''}`;
  if('role' in value)return `${roleLabels[value.role]} · ${modalityLabels[value.modality]} · ${value.description} · ${value.conditionality==='CONDITIONAL'?`Conditional — when: ${value.trigger}`:value.conditionality==='UNRESOLVED'?'Trigger unresolved':'Unconditional'}${value.qualification?` · Qualifications: ${value.qualification}`:''}${value.detail?` · Value: ${detailValue(value.detail)}`:''}`;
  if('kind' in value)return `${value.kind.replaceAll('_',' ').toLowerCase()} · ${value.obligation.toLowerCase()} · ${value.description}${value.minimumAgeYears!=null?` · minimum age: ${value.minimumAgeYears}`:''}${value.noticeMinutes!=null?` · notice: ${value.noticeMinutes} minutes`:''}`;
  return [value.name,value.address,value.entrance,value.instructions,value.latitude!=null?`Printed coordinates: ${value.latitude}, ${value.longitude} (unverified)`:null].filter(Boolean).join(' — ');
}
// Presentation only: use explicit obligations, deadlines and uncertainty, not inferred importance.
export function isReviewCritical(fact){
  if(fact.status!=='CLEAR')return true;
  const value=fact.value, assertion=value?.semantics || value;
  return value?.kind==='CANCELLATION' || value?.noticeMinutes!=null || value?.minimumAgeYears!=null
    || ['REQUIRED','PROHIBITED'].includes(assertion?.modality) || assertion?.role==='RESTRICTION'
    || (assertion?.role==='POLICY' && ['DATE','LOCAL_DATE_TIME'].includes(assertion.detail?.type));
}
export function summaryValue(value){
  if(value && typeof value==='object'){
    if('relation' in value){
      const lower=value.lower && semanticValue(value.lower.moment),upper=value.upper && semanticValue(value.upper.moment);
      const limits=lower && upper && lower===upper?`At ${lower}`:lower && upper?`From ${lower} to ${upper}`:lower?`${value.lower.inclusive?'At or after':'After'} ${lower}`:upper?`${value.upper.inclusive?'At or before':'Before'} ${upper}`:'Time not established';
      const boundaries=[value.lower && !value.lower.inclusive?'Start boundary excluded':null,value.upper && !value.upper.inclusive?'End boundary excluded':null].filter(Boolean).join('; ');
      return [limits,boundaries,value.conditionality==='CONDITIONAL'?`Only when ${value.trigger}`:value.conditionality==='UNRESOLVED'?'Condition not established':null].filter(Boolean).join(' · ');
    }
    const assertion=value.semantics || ('role' in value?value:null);
    if(assertion){
      return [assertion.modality==='PROHIBITED'?'Not permitted: '+assertion.description:assertion.description,
        assertion.conditionality==='CONDITIONAL'?`When: ${assertion.trigger}`:assertion.conditionality==='UNRESOLVED'?'Condition not established':null,
        assertion.qualification,assertion.detail?detailValue(assertion.detail):null,
        value.minimumAgeYears!=null?`Minimum age: ${value.minimumAgeYears}`:null,
        value.noticeMinutes!=null?`Notice: ${value.noticeMinutes} minutes`:null].filter(Boolean).join(' · ');
    }
  }
  return semanticValue(value);
}
function referenceLabel(ref){return `Booking ${ref.bookingIndex+1} · ${labels[ref.field.toLowerCase()] || ref.field.replaceAll('_',' ').toLowerCase()}${ref.conditionIndex!=null?` ${ref.conditionIndex+1}`:''}`;}
function LifecycleWarning({fact}){
  const reported=[fact.value,...(fact.alternatives || [])].filter(Boolean).map(semanticValue);
  const states=[...new Set(reported)];
  return <p className="document-review-attention" role="status">
    <strong>Booking status needs clarification.</strong>{' '}
    {states.length>0?`The document says ${states.join(' or ')}, so we cannot tell if this booking is still on.`:'The document does not say whether this booking is still on.'}
    {' '}Please clarify before confirming.
  </p>;
}
/** The meeting point's own name, used to describe "back at the pickup point" in words the traveller recognises. */
function meetingName(facts){
  const meeting=facts?.meetingPoint;
  return meeting?.status==='CLEAR' ? (meeting.value?.name || meeting.value?.entrance || null) : null;
}
/**
 * One everyday-language line for something the document could mean, or null when the value is not an ending location
 * (the caller then falls back to the technical wording). Says so when the exact spot of a named place is not stated.
 */
export function choiceLabel(value,meeting){
  if(!value || typeof value!=='object' || !('meaning' in value))return null;
  if(value.meaning==='SAME_AS_MEETING_POINT')return meeting?`Back at the pickup point (${meeting})`:'Back at the pickup point';
  if(value.meaning==='UNKNOWN')return 'Not known';
  const place=value.location;
  if(!place)return 'A different place (not named)';
  const name=place.name || place.address || 'A different place';
  const exact=place.address || place.entrance || place.latitude!=null;
  return exact?name:`${name} (exact spot not stated)`;
}
function Fact({label,fact,verification,compact=false,meeting=null}){
  const interpretation=fact.interpretation;
  const choices=fact.status==='AMBIGUOUS' && fact.alternatives?.length>0;
  const choiceIntro=fact.alternatives?.length===2?'Not clear — the document could mean either:':'Not clear — the document could mean one of these:';
  const describe=v=>choiceLabel(v,meeting) || (compact?summaryValue(v):semanticValue(v));
  const basis=interpretation?.basis || fact.derivation?.basis;
  return <div className="document-semantic-fact"><strong>{label}</strong><p>{choices
      ? choiceIntro
      : <>{fact.status!=='CLEAR' && <span className="document-fact-status">{statusLabels[fact.status]} · </span>}{compact?summaryValue(fact.value):semanticValue(fact.value)}</>}</p>
    {fact.alternatives?.length>0 && <ul className="document-fact-uncertainty" aria-label={`${label} competing claims`}>{fact.alternatives.map((v,i)=><li key={i}>{choices?describe(v):(compact?summaryValue(v):semanticValue(v))}</li>)}</ul>}
    {fact.uncertainty && <p className="document-fact-uncertainty">Uncertainty: {fact.uncertainty}</p>}
    {!compact && <details className="document-fact-evidence"><summary aria-label={`${fact.evidence.length>0?'AI-reported source evidence':'Source and interpretation'} · ${label}`}>Source &amp; details</summary>
      {fact.evidence.map((e,i)=><blockquote key={i}>
        {e.quotation}<footer>{e.bookingIndex==null?'Document/shared quotation':`Booking ${e.bookingIndex+1}`} · {e.bookingAssociation}{e.reportedPage?` · reported page ${e.reportedPage}`:''}</footer>
      </blockquote>)}
      {fact.evidence.length===0 && <p>No source quotation provided.</p>}
      <p>Interpretation basis: {basis?.replaceAll('_',' ').toLowerCase()}{fact.derivation?.inputs.length>0?` (${fact.derivation.inputs.join(', ')})`:''}</p>
      {fact.sourceExpressions?.length>0 && <p>Source expressions (AI-reported): {fact.sourceExpressions.join(' · ')}</p>}
      {interpretation?.dependencies.length>0 && <p>Supporting fact references: {interpretation.dependencies.map(referenceLabel).join('; ')}</p>}
      {interpretation?.calculation && <p>Model-proposed calculation: {interpretation.calculation.operation.replaceAll('_',' ').toLowerCase()} · {interpretation.calculation.temporalBasis==='WALL_CLOCK'?'Local wall-clock arithmetic; provisional for elapsed time':'Elapsed-time arithmetic'} · {interpretation.calculation.operands.map(referenceLabel).join('; ')} · {interpretation.calculation.unit.toLowerCase()}</p>}
      {verification && <p>{verification==='LOCAL_ARITHMETIC_VERIFIED'?'Application checked local arithmetic; elapsed time is not established.':'Application checked elapsed arithmetic from structured inputs.'} This does not independently verify source evidence.</p>}
    </details>}
  </div>;
}
function ExtractedBookingFacts({review}){
  const facts=review.originalFactsV3 || review.originalFacts;
  const lifecycleDetails=facts.lifecycle && <>
    <Fact label="Documentary booking validity" fact={facts.lifecycle}/>
    {review.originalFactsV3 && <p role="status">{review.eligibility?.disposition==='ACTIVE_ELIGIBLE'?'Original AI-reported active booking — eligibility remains subject to validation and acceptance.':review.eligibility?.disposition==='HISTORICAL'?'Original AI-reported historical booking — excluded unless explicitly clarified and accepted.':'Original AI validity is provisional or unresolved; an explicit user clarification may be required.'}</p>}
  </>;
  const clearLifecycle=facts.lifecycle?.status==='CLEAR' && !facts.lifecycle.uncertainty && !facts.lifecycle.alternatives.length;
  return <section className="document-booking-details" aria-label={`Original extracted facts · Booking ${review.bookingIndex+1}`}>
    {clearLifecycle
      ? <details className="document-review-notes"><summary>Original booking status: {semanticValue(facts.lifecycle.value)}</summary>{lifecycleDetails}</details>
      : lifecycleDetails}
    {facts.replaces?.length>0 && <section aria-label="Replacement relationships"><h4>Replaces earlier booking</h4>
      {facts.replaces.map((f,i)=><Fact key={i} label={`Replacement relationship ${i+1}`} fact={f}/>)}</section>}
    <h4>Original extracted details</h4>
    <div className="document-form-grid document-booking-grid">{Object.entries(labels).map(([field,label])=><Fact key={field} label={review.originalFactsV3 && field==='durationMinutes'?'Duration (minutes)':label} fact={facts[field]} meeting={meetingName(facts)} verification={review.calculationVerifications?.[field.replace(/[A-Z]/g,c=>`_${c}`).toUpperCase()]}/>)}</div>
    {facts.temporalConstraints?.length>0 && <section aria-label="Documentary temporal constraints">
      <h4>Temporal requirements</h4><p>Boundary semantics are preserved. A boundary timestamp alone does not establish a permissible arrival.</p>
      {facts.temporalConstraints.map((c,i)=><Fact key={i} label={`${c.target.replaceAll('_',' ')} constraint`} fact={c.fact}/>)}
    </section>}
    <h4>Requirements, restrictions and policies</h4>
    <details className="document-review-notes"><summary>How these conditions are used</summary><p>Review information only; no new cancellation or participation enforcement is applied.</p></details>
    {facts.conditions.length===0?<p>No conditions established.</p>:facts.conditions.map((f,i)=><Fact key={i} label={`Condition ${i+1}`} fact={f}/>)}
    <details className="document-review-notes"><summary>About these extracted details</summary><p>AI interpretation and reported quotations are not independent document verification. Documentary locations are not geographically verified.</p></details>
    {review.calculatedArrivalLocal && <p>Calculated arrival candidate: {review.calculatedArrivalLocal}. Based on structured temporal facts; not independent documentary verification.</p>}
  </section>;
}

/** Every piece of text in this booking's facts (values and quoted evidence alike), so a note can be matched to its sentence. */
function documentTexts(node,found=[]){
  if(typeof node==='string')found.push(node);
  else if(node && typeof node==='object')Object.values(node).forEach(child=>documentTexts(child,found));
  return found;
}
const tidy=text=>text.replace(/\s+/g,' ').trim();
/**
 * Turns the server's note about a time found only in free text into one sentence a traveller can read: the document's own
 * sentence containing that time, then a reminder that the time is not in the schedule. Falls back to the server's wording
 * if the note is not in the expected shape.
 */
export function timeNoteSentence(note,facts){
  const match=/^The document also gives \d{2}:\d{2} in the .+? \("(.*)"\), but no time field of this booking holds it\.$/.exec(note);
  if(!match)return note;
  const excerpt=tidy(match[1].replace(/^…/,'').replace(/…$/,''));
  const sentences=documentTexts(facts||{}).flatMap(text=>tidy(text).split(/(?<=[.!?])\s+/));
  let sentence=sentences.find(s=>s.includes(excerpt)) || excerpt;
  sentence=sentence.charAt(0).toUpperCase()+sentence.slice(1);
  if(!/[.!?]$/.test(sentence))sentence+='.';
  return `${sentence} This time isn't in the booking's schedule above.`;
}
/** Lists times the document mentioned only in its wording; shown for information and never blocks confirming. */
function UnstructuredTimeNotes({notes,facts}){
  if(!notes?.length)return null;
  const lines=[...new Set(notes.map(note=>timeNoteSentence(note,facts)))];
  return <section className="document-review-attention" role="note" aria-label="Also in the document">
    <strong>Also in the document</strong>
    <ul>{lines.map((line,i)=><li key={i}>{line}</li>)}</ul>
  </section>;
}

export default function TourBookingDetails({review,confirmationControls,currentState}){
  const facts=review.originalFactsV3;
  if(!facts)return <div aria-label={`Details found in your document · Booking ${review.bookingIndex+1}`}><ExtractedBookingFacts review={review}/></div>;
    return <section className="document-booking-details" aria-label={`Details found in your document · Booking ${review.bookingIndex+1}`}>
    {currentState?.status==='CONFIRMED' && <h4>Original extracted booking details</h4>}
    <div className="document-form-grid document-booking-grid">
      {summaryFields.map(field=>
          <Fact
              key={field}
              label={labels[field]}
              fact={facts[field]}
              meeting={meetingName(facts)}
              compact
          />
      )}
    </div>

    {currentState?.acceptedLifecycle ? <p className="document-review-attention"><strong>Booking status</strong>{': '} {currentState.eligibility.lifecycleState} · Clarification accepted</p> : facts.lifecycle && (
        facts.lifecycle.status !== 'CLEAR' ||
        facts.lifecycle.uncertainty ||
        facts.lifecycle.alternatives?.length > 0
            ? <LifecycleWarning fact={facts.lifecycle}/>
            : currentState?.status ? null : <p className="document-review-attention">
              <strong>Booking status</strong>{': '}{' '}
              {semanticValue(facts.lifecycle.value)}
            </p>
    )}
    {currentState?.acceptedLifecycle && <details className="document-review-notes"><summary>Original document booking status and evidence</summary><Fact label="Original booking status" fact={facts.lifecycle}/></details>}
    {facts.replaces?.length>0 && <div className="document-review-attention"><h4>Replaces earlier booking</h4>{facts.replaces.map((fact,i)=><Fact key={i} label={`Replacement relationship ${i+1}`} fact={fact} compact/>)}</div>}
    <UnstructuredTimeNotes notes={review.unstructuredTimeNotes} facts={facts}/>
    {confirmationControls}
  </section>;
}
