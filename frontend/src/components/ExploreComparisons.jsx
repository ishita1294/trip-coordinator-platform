import { useState } from 'react';
import { formatDayTime, formatTime } from '../utils/dateFormat.js';
import { durationText } from '../utils/planPreview.js';
import { comparisonSentence, whatIfSentence, wholeMinutes } from '../utils/comparisonWords.js';
import { usePlaceNames } from '../hooks/usePlaceNames.js';
import { NEXT, stopTitle } from '../utils/stopNames.js';

const modes = { WALK: 'Walking', DRIVE: 'Driving', TRANSIT: 'Transit' };
const NOT_LISTED = 'Not listed - check before going';
const hours = { UNKNOWN: NOT_LISTED, NOT_ASSESSED_FOR_WINDOW: NOT_LISTED, OUTSIDE_VERIFIED_COVERAGE: NOT_LISTED,
  PUBLISHED_OPEN_AT_ARRIVAL: 'Open during this window', PUBLISHED_OPEN_INTERVAL: 'Open during this window',
  CLOSED_AT_ARRIVAL: "Closed when you'd arrive", CLOSED_DURING_WINDOW: 'Closed during this visit' };
const minuteNumber = wholeMinutes;
const duration = seconds => seconds == null ? 'Unknown' : `${minuteNumber(seconds)} min`;
const wholeMin = value => value == null ? 'Unknown' : `${value} min`;
const minutes = value => value == null ? 'Unknown' : durationText(value);
const clock = (value, zone) => formatDayTime(value, { zone });
const reasons = values => values?.length
  ? <ul className="explore-comparison-reasons">{values.map(reason => <li key={reason.code}>{reason.detail}</li>)}</ul> : '';
const sourceLinks = values => values.map((item, index) => /^https?:\/\//i.test(item.uri || '')
  ? <a key={index} href={item.uri} target="_blank" rel="noreferrer">{item.name} </a>
  : <span key={index}>{item.name} </span>);

function settingsLine(alternative, openEnded, names) {
  const zone = alternative.commitment?.timeZone;
  const leaving = `${modes[alternative.inputs.mode]}, leaving ${clock(alternative.inputs.departureAt, zone)}`;
  const back = alternative.commitment?.requiredArrivalAt;
  if (openEnded || !back) return `${leaving}.`;
  const stop = stopTitle(alternative.commitment, names, NEXT);
  return `${leaving}, back by ${formatTime(back, { zone })}${stop ? ` for ${stop}` : ''}.`;
}

/**
 * The travel times of one place in whole minutes, each part rounded once, with the total built by adding the rounded parts
 * (so "1 + 5" can never be shown next to a total of "5"). Any part the server does not know stays null. Anything in the total
 * that is not outbound or onward travel (for example a move to the starting point) is rounded once and added too.
 */
export function roundedTravel(facts) {
  if (!facts) return { outbound: null, onward: null, total: null };
  const outbound = facts.outboundTravelSeconds == null ? null : wholeMinutes(facts.outboundTravelSeconds);
  const onward = facts.onwardTravelSeconds == null ? null : wholeMinutes(facts.onwardTravelSeconds);
  if (facts.totalTravelSeconds == null) return { outbound, onward, total: null };
  const other = facts.totalTravelSeconds - (facts.outboundTravelSeconds || 0) - (facts.onwardTravelSeconds || 0);
  return { outbound, onward, total: (outbound || 0) + (onward || 0) + wholeMinutes(other) };
}

export function travelMinutesChange(first, second) {
  const before = roundedTravel(first).total;
  const after = roundedTravel(second).total;
  return before == null || after == null ? null : after - before;
}

export default function ExploreComparisons({ response, selectedPlaceIds, selectedPlaces, preference, intent, children }) {
  const [scenarioIndex, setScenarioIndex] = useState(0);
  const { names } = usePlaceNames();
  const baseline = response.alternatives[0];
  const openEnded = baseline.contextStatus === 'OPEN_ENDED';
  const activeIndex = Math.min(scenarioIndex, response.alternatives.length - 1);
  const selected = response.alternatives[activeIndex];
  const facts = (alternative, id) => alternative.facts.find(value => value.placeId === id);
  const candidate = (alternative, id) => [...alternative.candidates, ...(alternative.openEnded || [])].find(value => value.place.id === id);
  const metadata = id => {
    const verified = response.alternatives.flatMap(a => [...a.candidates, ...(a.openEnded || [])]).find(value =>
      value.place.id === id)?.place;
    const selectedPlace = selectedPlaces.find(place => place.id === id);
    return verified || (selectedPlace ? { id, name: selectedPlace.name, primaryType: selectedPlace.primaryType } : null);
  };
  const pair = response.destinationComparisons.find(value => value.scenarioIndex === activeIndex);
  const firstName = metadata(pair?.firstPlaceId)?.name, secondName = metadata(pair?.secondPlaceId)?.name;
  const providerAttributions =
    response.alternatives.flatMap(a => [...a.candidates,
    ...(a.openEnded || [])].flatMap(value => [...(value.place.attributions || []), ...(value.outbound?.attributions || []),
    ...(value.returnPlan?.route?.attributions || [])])).filter((value,index,all) => all.findIndex(item => item.name === value.name
    && item.uri === value.uri) === index);
  // The summary uses the same rounded totals as the table, so the shown numbers always add up.
  const sentence = pair && comparisonSentence(secondName, pair.difference, openEnded,
    travelMinutesChange(facts(selected, pair.firstPlaceId), facts(selected, pair.secondPlaceId)));
  const cells = (label, read) => <tr key={label}>
    <th scope="row">{label}</th>{selectedPlaceIds.map(id => <td key={id}>{read(facts(selected, id), candidate(selected, id))}</td>)}</tr>;
  return <div className="explore-comparisons">
    <h4>Destination versus destination</h4>
    {response.alternatives.length > 1 && <label className="explore-field">Compare destinations under<select value={activeIndex}
      onChange={event => setScenarioIndex(Number(event.target.value))}>{response.alternatives.map((alternative,index) =>
      <option key={index} value={index}>{alternative.inputs.name}</option>)}</select></label>}
    <p className="explore-muted">{settingsLine(selected, openEnded, names)}</p>
    {!['OPEN_ENDED', 'READY'].includes(selected.contextStatus)
      && <p className="explore-notice">This scenario could not be assessed: {selected.contextStatus.replaceAll('_',
      ' ').toLowerCase()}. {selected.warnings.join(' ')}</p>}
    <div className="explore-comparison-scroll"><table className="explore-comparison-table"><thead>
      <tr>
      <th scope="col"></th>
      {selectedPlaceIds.map(id => { const place = metadata(id); return <th scope="col" key={id}>{place?.name || id}
<span className="explore-muted">{place?.primaryType?.replaceAll('_', ' ') || 'Category unknown'}</span>
      <span className="explore-muted">{place?.rating != null
? `${place.rating}/5 · ${place.reviewCount == null ? 'review count unknown' : `${place.reviewCount.toLocaleString()} reviews`}`
: 'Rating evidence unavailable'}</span>
      {preference !== 'ANYTHING' && <span className="explore-muted">
{place?.interests?.includes(preference) && (!intent || place?.intents?.includes(intent))
? 'Matches selected preference / intent' : 'Preference relevance needs checking'}</span>}</th>; })}</tr>
      </thead>
      <tbody>
      {cells('Travel there', value => wholeMin(roundedTravel(value).outbound))}
      {!openEnded && cells('Travel to your next stop', value => <>{wholeMin(roundedTravel(value).onward)}{value
        && !value.onwardTimingVerified && ' · timing unverified'}</>)}
      {cells(openEnded ? 'Travel time' : 'Total travel', value => <strong>{wholeMin(roundedTravel(value).total)}</strong>)}
      {!openEnded && cells('Time there', value => <strong>{minutes(value?.availableVisitMinutes)}{value?.status === 'CONDITIONAL'
        && ' · provisional'}</strong>)}
      {!openEnded && cells('Leave by', value => <>{clock(value?.latestDepartureAt, selected.commitment?.timeZone)}{value
        && !value.onwardTimingVerified && ' · unverified'}</>)}
      {cells('Opening hours', value => hours[value?.openingHoursConfidence] || 'Not assessed')}
      {selectedPlaceIds.some(id => facts(selected, id)?.reasons?.length) && cells('Check before going', value => value
        ? reasons(value.reasons) : 'Not checked')}
    </tbody></table></div>
    {pair && sentence && <p className="explore-comparison-deltas" role="status">{sentence}</p>}
    {selectedPlaceIds.length < 2
      && <p className="explore-muted">Select a second destination to compare their travel effort and verified evidence.</p>}
    {children}
    {response.alternatives.length > 1 && <>{selectedPlaceIds.map(id => {
      const original = facts(baseline, id);
      return response.alternatives.slice(1).map((alternative, offset) => {
        const alternativeFacts = facts(alternative,id), difference =
          response.comparisons.find(c => c.placeId === id && c.scenarioIndex === offset + 1)?.difference;
        return <section className="explore-whatif-destination" key={`${id}-${offset}`}>
          <p className="explore-comparison-deltas">{whatIfSentence(metadata(id)?.name || id, alternativeFacts, original, difference,
            openEnded)}</p>
          {!['OPEN_ENDED', 'READY'].includes(alternative.contextStatus)
            && <p className="explore-notice">Alternative not assessed: {alternative.contextStatus.replaceAll('_',
            ' ').toLowerCase()}. {alternative.warnings.join(' ')}</p>}
        </section>;
      });
    })}</>}
    <p className="explore-muted">Times are estimates; check before going.</p>
    {providerAttributions.length > 0 && <p className="explore-attribution">{sourceLinks(providerAttributions)}</p>}
    <p className="explore-google" translate="no">Google Maps</p>
  </div>;
}
