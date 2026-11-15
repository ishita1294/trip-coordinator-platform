import { useState } from 'react';
import { formatDayTime } from '../utils/dateFormat.js';

const modes = { WALK: 'Walking', DRIVE: 'Driving', TRANSIT: 'Transit' };
const hours = { UNKNOWN: 'Unknown — verify with venue', NOT_ASSESSED_FOR_WINDOW: 'Window not verified', PUBLISHED_OPEN_AT_ARRIVAL: 'Published hours cover estimated arrival', CLOSED_AT_ARRIVAL: 'Closed at estimated arrival', CLOSED_DURING_WINDOW: 'Published hours exclude this visit', OUTSIDE_VERIFIED_COVERAGE: 'Outside verified coverage', PUBLISHED_OPEN_INTERVAL: 'Published hours cover this window' };
const minuteNumber = seconds => Number((seconds / 60).toFixed(1));
const duration = seconds => seconds == null ? 'Unknown' : `${minuteNumber(seconds)} min`;
const minutes = value => value == null ? 'Unknown' : `${value} min`;
/** Shows an exact moment in the shared "Thu 12 Nov, 9:00 AM" format, in the given time zone. */
const clock = (value, zone) => formatDayTime(value, { zone });
const change = (value, seconds = false) => value == null ? 'Not comparable' : value === 0 ? 'No change' : `${value > 0 ? '+' : '−'}${seconds ? minuteNumber(Math.abs(value)) : Math.abs(value)} min`;
const status = value => value ? <span className={`explore-badge ${value === 'FEASIBLE' ? 'is-feasible' : value === 'INFEASIBLE' ? 'is-infeasible' : 'is-conditional'}`}>{value === 'SUITABLE' ? 'Worth considering' : value === 'VERIFY_DETAILS' ? 'Verify details' : value === 'UNAVAILABLE' ? 'Unavailable at this departure' : value === 'FEASIBLE' ? 'Feasible' : value === 'CONDITIONAL' ? 'Conditional — verify' : 'Infeasible'}</span> : 'Not assessed';
const reasons = values => values?.length ? <ul className="explore-comparison-reasons">{values.map(reason => <li key={reason.code}>{reason.detail}</li>)}</ul> : 'No identified uncertainty';
const sourceLinks = values => values.map((item, index) => /^https?:\/\//i.test(item.uri || '') ? <a key={index} href={item.uri} target="_blank" rel="noreferrer">{item.name} </a> : <span key={index}>{item.name} </span>);

// Presentation only. Facts and signed differences come from the scenario service.
export default function ExploreComparisons({ response, selectedPlaceIds, selectedPlaces, preference, intent, children }) {
  const [scenarioIndex, setScenarioIndex] = useState(0);
  const baseline = response.alternatives[0];
  const openEnded = baseline.contextStatus === 'OPEN_ENDED';
  const activeIndex = Math.min(scenarioIndex, response.alternatives.length - 1);
  const selected = response.alternatives[activeIndex];
  const facts = (alternative, id) => alternative.facts.find(value => value.placeId === id);
  const candidate = (alternative, id) => [...alternative.candidates, ...(alternative.openEnded || [])].find(value => value.place.id === id);
  const metadata = id => {
    const verified = response.alternatives.flatMap(a => [...a.candidates, ...(a.openEnded || [])]).find(value => value.place.id === id)?.place;
    const selectedPlace = selectedPlaces.find(place => place.id === id);
    // Retain identity when a scenario is blocked, without substituting old assessment facts.
    return verified || (selectedPlace ? { id, name: selectedPlace.name, primaryType: selectedPlace.primaryType } : null);
  };
  const pair = response.destinationComparisons.find(value => value.scenarioIndex === activeIndex);
  const firstName = metadata(pair?.firstPlaceId)?.name, secondName = metadata(pair?.secondPlaceId)?.name;
  const providerAttributions = response.alternatives.flatMap(a => [...a.candidates, ...(a.openEnded || [])].flatMap(value => [...(value.place.attributions || []), ...(value.outbound?.attributions || []), ...(value.returnPlan?.route?.attributions || [])])).filter((value,index,all) => all.findIndex(item => item.name === value.name && item.uri === value.uri) === index);
  const cells = (label, read) => <tr key={label}><th scope="row">{label}</th>{selectedPlaceIds.map(id => <td key={id}>{read(facts(selected, id), candidate(selected, id))}</td>)}</tr>;
  return <div className="explore-comparisons">
    <h4>Destination versus destination</h4>
    {response.alternatives.length > 1 && <label className="explore-field">Compare destinations under<select value={activeIndex} onChange={event => setScenarioIndex(Number(event.target.value))}>{response.alternatives.map((alternative,index) => <option key={index} value={index}>{alternative.inputs.name}</option>)}</select></label>}
    <p className="explore-muted">{modes[selected.inputs.mode]} · depart {clock(selected.inputs.departureAt, selected.commitment?.timeZone)} · {openEnded ? 'exploring without a scheduled arrival deadline' : `arrive by ${clock(selected.commitment?.requiredArrivalAt, selected.commitment?.timeZone)} · ${selected.commitment?.arrivalLeadMinutes ?? 'Unknown'} min arrival buffer`} · {selected.inputs.minimumVisitMinutes == null ? 'no minimum visit requested' : `${selected.inputs.minimumVisitMinutes} min minimum visit`}</p>
    {selected.inputs.journeyModes && <p className="explore-muted">To starting point: {modes[selected.inputs.journeyModes.repositioning]} · To destinations: {modes[selected.inputs.journeyModes.exploration]}{selected.commitment && <> · To next booking: {modes[selected.inputs.journeyModes.onward]}</>}</p>}
    {!['OPEN_ENDED', 'READY'].includes(selected.contextStatus) && <p className="explore-notice">This scenario could not be assessed: {selected.contextStatus.replaceAll('_', ' ').toLowerCase()}. {selected.warnings.join(' ')}</p>}
    <div className="explore-comparison-scroll"><table className="explore-comparison-table"><thead><tr><th scope="col">Decision facts</th>{selectedPlaceIds.map(id => { const place = metadata(id); return <th scope="col" key={id}>{place?.name || id}<span className="explore-muted">{place?.primaryType?.replaceAll('_', ' ') || 'Category unknown'}</span><span className="explore-muted">{place?.rating != null ? `${place.rating}/5 · ${place.reviewCount == null ? 'review count unknown' : `${place.reviewCount.toLocaleString()} reviews`}` : 'Rating evidence unavailable'}</span><span className="explore-muted">{preference === 'ANYTHING' ? place?.interests?.length ? 'Relevant activity category' : 'Activity relevance unverified' : place?.interests?.includes(preference) && (!intent || place?.intents?.includes(intent)) ? 'Matches selected preference / intent' : 'Preference relevance needs checking'}</span></th>; })}</tr></thead><tbody>
      {cells(openEnded ? 'Discovery suitability' : 'Feasibility', (value, place) => status(openEnded ? place?.suitability : value?.status))}
      {cells('Travel there', value => duration(value?.outboundTravelSeconds))}
      {!openEnded && cells('Onward travel estimate', value => <>{duration(value?.onwardTravelSeconds)}{value && !value.onwardTimingVerified && ' · timing unverified'}</>)}
      {cells(openEnded ? 'Travel time' : 'Total travel effort', value => <strong>{duration(value?.totalTravelSeconds)}</strong>)}
      {!openEnded && cells('Available visiting time', value => <strong>{minutes(value?.availableVisitMinutes)}{value?.status === 'CONDITIONAL' && ' · provisional'}</strong>)}
      {!openEnded && cells('Latest departure from place', value => <>{clock(value?.latestDepartureAt, selected.commitment?.timeZone)}{value && !value.onwardTimingVerified && ' · unverified'}</>)}
      {cells('Opening-hours evidence', value => hours[value?.openingHoursConfidence] || 'Not assessed')}
      {cells('Specific uncertainty / constraints', value => value ? reasons(value.reasons) : 'Missing assessment; do not assume this fits')}
    </tbody></table></div>
    {pair && <div className="explore-comparison-deltas" role="status"><strong>{secondName} compared with {firstName}</strong>{!openEnded && <span>Visiting time: {change(pair.difference.visitingMinutesChange)}</span>}<span>Total travel: {change(pair.difference.totalTravelSecondsChange, true)}</span><p className="explore-muted">{pair.explanation}{!openEnded && (pair.difference.firstStatus !== 'FEASIBLE' || pair.difference.secondStatus !== 'FEASIBLE') ? ' Conditional values require verification; hard violations still exclude an option.' : ''}</p></div>}
    {selectedPlaceIds.length < 2 && <p className="explore-muted">Select a second destination to compare their travel effort and verified evidence.</p>}
    {children}
    {response.alternatives.length > 1 && <><h4>Original versus what-if</h4>{selectedPlaceIds.map(id => {
      const original = facts(baseline, id);
      return response.alternatives.slice(1).map((alternative, offset) => {
        const alternativeFacts = facts(alternative,id), difference = response.comparisons.find(c => c.placeId === id && c.scenarioIndex === offset + 1)?.difference;
        const row = (label, left, right, delta = '—') => <tr key={label}><th scope="row">{label}</th><td>{left}</td><td>{right}</td><td>{delta}</td></tr>;
        return <section className="explore-whatif-destination" key={`${id}-${offset}`}><h5>{metadata(id)?.name || id}</h5>
          <div className="explore-comparison-deltas">{!openEnded && <span>Visit: {minutes(original?.availableVisitMinutes)} → {minutes(alternativeFacts?.availableVisitMinutes)} <strong>({change(difference?.visitingMinutesChange)})</strong></span>}<span>Travel: {duration(original?.totalTravelSeconds)} → {duration(alternativeFacts?.totalTravelSeconds)} <strong>({change(difference?.totalTravelSecondsChange,true)})</strong></span><span>{status(openEnded ? candidate(baseline,id)?.suitability : original?.status)} → {status(openEnded ? candidate(alternative,id)?.suitability : alternativeFacts?.status)}</span></div>
          {!['OPEN_ENDED', 'READY'].includes(alternative.contextStatus) && <p className="explore-notice">Alternative not assessed: {alternative.contextStatus.replaceAll('_', ' ').toLowerCase()}. {alternative.warnings.join(' ')}</p>}
          <details className="explore-details"><summary>Inputs, timing & route differences</summary><div className="explore-comparison-scroll"><table className="explore-comparison-table explore-whatif-table"><thead><tr><th scope="col">Input / outcome</th><th scope="col">{baseline.inputs.name}</th><th scope="col">{alternative.inputs.name}</th><th scope="col">Change</th></tr></thead><tbody>
            {row('Travel mode',modes[baseline.inputs.mode],modes[alternative.inputs.mode],baseline.inputs.mode === alternative.inputs.mode ? 'Unchanged' : 'Changed')}
            {row('Departure',clock(baseline.inputs.departureAt,baseline.commitment?.timeZone),clock(alternative.inputs.departureAt,alternative.commitment?.timeZone),change(difference?.departureSecondsChange,true))}
            {row('Minimum visit',baseline.inputs.minimumVisitMinutes == null ? 'No minimum' : minutes(baseline.inputs.minimumVisitMinutes),alternative.inputs.minimumVisitMinutes == null ? 'No minimum' : minutes(alternative.inputs.minimumVisitMinutes))}
            {!openEnded && row('Arrival buffer',minutes(baseline.commitment?.arrivalLeadMinutes),minutes(alternative.commitment?.arrivalLeadMinutes))}
            {!openEnded && row('Required arrival',clock(baseline.commitment?.requiredArrivalAt,baseline.commitment?.timeZone),clock(alternative.commitment?.requiredArrivalAt,alternative.commitment?.timeZone),change(difference?.requiredArrivalSecondsChange,true))}
            {row('Travel there',duration(original?.outboundTravelSeconds),duration(alternativeFacts?.outboundTravelSeconds),change(difference?.outboundTravelSecondsChange,true))}
            {!openEnded && row('Onward travel',duration(original?.onwardTravelSeconds),duration(alternativeFacts?.onwardTravelSeconds),change(difference?.onwardTravelSecondsChange,true))}
            {row('Total travel',duration(original?.totalTravelSeconds),duration(alternativeFacts?.totalTravelSeconds),change(difference?.totalTravelSecondsChange,true))}
            {!openEnded && row('Available visit',minutes(original?.availableVisitMinutes),minutes(alternativeFacts?.availableVisitMinutes),change(difference?.visitingMinutesChange))}
            {!openEnded && row('Latest departure from place',clock(original?.latestDepartureAt,baseline.commitment?.timeZone),clock(alternativeFacts?.latestDepartureAt,alternative.commitment?.timeZone),change(difference?.latestDepartureSecondsChange,true))}
            {row('Opening hours',hours[original?.openingHoursConfidence] || 'Unknown',hours[alternativeFacts?.openingHoursConfidence] || 'Unknown')}
          </tbody></table></div></details>
          {difference && <details className="explore-details"><summary>New / resolved uncertainty and constraints</summary><p><strong>New:</strong></p>{reasons(difference.newUncertainty)}<p><strong>Resolved:</strong></p>{reasons(difference.resolvedUncertainty)}<p><strong>Not rechecked / still unknown:</strong></p>{reasons(difference.notRecheckedUncertainty)}<p className="explore-muted">Only identified reasons are compared; resolution of one uncertainty does not verify other missing facts.</p></details>}
        </section>;
      });
    })}</>}
    <details className="explore-details"><summary>Detailed routes, evidence & attribution</summary>{response.alternatives.map((alternative,index) => <div key={index}><h5>{alternative.inputs.name}</h5>{[...alternative.candidates, ...(alternative.openEnded || [])].map(value => <div key={value.place.id}><strong>{value.place.name}</strong><p>Outbound: {clock(value.outbound?.departureAt,alternative.commitment?.timeZone)} → {clock(value.outbound?.arrivalAt,alternative.commitment?.timeZone)} · {value.outbound?.distanceMeters ?? 'Unknown'} metres</p>{!openEnded && <p>Onward: {clock(value.returnPlan?.route?.departureAt,alternative.commitment?.timeZone)} → {clock(value.returnPlan?.route?.arrivalAt,alternative.commitment?.timeZone)} · {value.returnPlan?.route?.distanceMeters ?? 'Unknown'} metres · {value.returnPlan?.timingVerified ? 'timing checked' : 'timing unverified'}</p>}{reasons(value.reasons)}{[...new Set([...(value.outbound?.warnings || []), ...(value.returnPlan?.route?.warnings || [])])].map(warning => <p key={warning}>{warning}</p>)}<p className="explore-attribution">{sourceLinks([...(value.place.attributions || []), ...(value.outbound?.attributions || []), ...(value.returnPlan?.route?.attributions || [])])}</p></div>)}</div>)}</details>
    <p className="explore-muted">{openEnded && `Times shown in ${Intl.DateTimeFormat().resolvedOptions().timeZone} (device display timezone, not destination evidence). `}Provider estimates are not guarantees. Published opening hours do not verify ticket availability. Assessed {clock(response.assessedAt)}; valid until {clock(response.expiresAt)}.</p>
    {providerAttributions.length > 0 && <p className="explore-attribution">{sourceLinks(providerAttributions)}</p>}
    <p className="explore-google" translate="no">Google Maps</p>
  </div>;
}
