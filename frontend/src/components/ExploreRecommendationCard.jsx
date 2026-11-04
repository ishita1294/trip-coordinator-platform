const minutes = route => route?.departureAt && route?.arrivalAt ? Math.ceil((new Date(route.arrivalAt) - new Date(route.departureAt)) / 60000) : null;
const safeLink = uri => /^https?:\/\//i.test(uri || '') ? uri : undefined;
const modeText = { WALK: 'on foot', DRIVE: 'by car', TRANSIT: 'by transit' };
const categories = { movie_theater: 'Cinema', performing_arts_theater: 'Theatre', amusement_center: 'Games & entertainment', hindu_temple: 'Temple', shopping_mall: 'Shopping centre', womens_clothing_store: 'Fashion', clothing_store: 'Fashion', sportswear_store: 'Sportswear', flea_market: 'Flea market', cafe: 'Café', coffee_shop: 'Coffee shop' };
const placeCategory = place => categories[place.primaryType] || place.primaryType?.replaceAll('_', ' ') || 'Category not verified';
// Responses from an older backend can still be in a tab during deployment.
// Rebuild a visit reason from structured category evidence; never clip provider prose.
function recommendationSummary(candidate) {
  const text = candidate.explanation?.trim() || '';
  const technical = /outbound|provider[- ]listed|provider categories|open[- ]ended visit|no deadline|visiting window.*assumed|rating|reviews|\b\d+\s*(?:min(?:utes)?|hours?)\b/i;
  if (text && text.length <= 220 && text.split(/[.!?]\s+/).length <= 2 && !technical.test(text)) return text;
  const primary = candidate.place.primaryType;
  const reasons = {
    cafe: 'An option for a meal, coffee or refreshment stop.', coffee_shop: 'A place to stop for coffee.',
    restaurant: 'An option for a meal.', bakery: 'A place to pick up baked food or refreshments.',
    hindu_temple: 'A temple to consider if a spiritual or cultural visit interests you.',
    museum: 'An option for a museum visit if you want to explore culture or history.',
    art_gallery: 'A place to browse art.', park: 'An option for spending time outdoors.', garden: 'An option for a garden visit.',
    shopping_mall: 'A shopping centre for browsing several shops in one stop.',
    clothing_store: 'A place to browse fashion or footwear.', womens_clothing_store: 'A place to browse fashion.',
    sportswear_store: 'A place to browse sportswear.', shoe_store: 'A place to browse footwear.',
    market: 'A market option for browsing stalls and shops.', flea_market: 'An option for browsing flea-market stalls.',
    movie_theater: 'A cinema option if you feel like watching a film.',
    bowling_alley: 'An option for a bowling outing.', video_arcade: 'An option for games.',
    performing_arts_theater: 'A venue for live entertainment; check what is on before going.',
    concert_hall: 'A concert venue; check what is on before going.'
  };
  if (reasons[primary]) return reasons[primary];
  if (primary?.endsWith('restaurant')) return 'An option for a meal.';
  const interests = candidate.place.interests || [];
  if (interests.includes('FOOD')) return 'An option for a meal, coffee or refreshment stop.';
  if (interests.includes('SHOPPING')) return 'An option for browsing shops.';
  if (interests.includes('CULTURE')) return 'An option for a cultural visit.';
  if (interests.includes('OUTDOORS')) return 'An option for spending time outdoors.';
  if (interests.includes('ENTERTAINMENT')) return 'An option for a leisure outing; check what is available before going.';
  return 'Check what this place offers before choosing it.';
}

function availabilityNote(candidate, openEnded) {
  if (openEnded) {
    if (!candidate.outbound) return 'Travel could not be checked — verify before going.';
    if (candidate.reasons?.some(r => r.code === 'MINIMUM_DURATION_NOT_MET')) return 'Closes too soon for your requested visit.';
    if (candidate.openingHoursEvidence === 'CLOSED_AT_ARRIVAL') return 'Closed at your estimated arrival.';
    if (candidate.reasons?.some(r => r.code === 'LATE_NIGHT_OPENING_UNVERIFIED')) return 'Late-night opening is unverified — check before going.';
    if (candidate.reasons?.some(r => ['ROUTE_WARNING', 'LATE_NIGHT_ACCESS_UNVERIFIED'].includes(r.code))) return 'Travel or access needs checking — see details before going.';
    if (candidate.openingHoursEvidence === 'PUBLISHED_OPEN_AT_ARRIVAL') return candidate.reasons?.some(r => r.code === 'ADMISSION_UNVERIFIED') ? 'Open when you arrive; check entry or ticket availability.' : 'Opening hours show open when you arrive.';
    return 'Opening hours are unverified — check before going.';
  }
  if (candidate.status === 'INFEASIBLE') return 'Does not fit this plan — see the timing constraints.';
  if (candidate.status === 'CONDITIONAL') return 'May fit, but timing or access needs checking.';
  return candidate.availableVisitMinutes != null ? `Up to ${candidate.availableVisitMinutes} minutes to visit before your next commitment.` : null;
}

export default function ExploreRecommendationCard({ candidate, openEnded, timeZone, minimumVisitMinutes, checked, compareDisabled, onCompare, time, attribution, noNextCommitment = false }) {
  const { place } = candidate, back = candidate.returnPlan?.route;
  const travel = minutes(candidate.outbound), onward = minutes(back);
  const note = noNextCommitment && candidate.status==='FEASIBLE' && candidate.availableVisitMinutes!=null ? `Up to ${candidate.availableVisitMinutes} minutes within your selected window.` : availabilityNote(candidate, openEnded);
  const explanation = recommendationSummary(candidate);
  const sources = [...(place.attributions || []), ...(candidate.outbound?.attributions || []), ...(back?.attributions || [])];
  return <article className="explore-card explore-recommendation">
    <h3>{place.name}</h3>
    <p className="explore-muted">{placeCategory(place)}</p>
    {(place.rating != null || place.reviewCount != null) && <p className="explore-reputation">{place.rating != null && `${place.rating} / 5`}{place.rating != null && place.reviewCount != null && ' · '}{place.reviewCount != null && `${place.reviewCount.toLocaleString()} reviews`}</p>}
    <p className="explore-visit-time">{travel == null ? 'Travel time not verified' : `About ${travel} minutes ${modeText[candidate.outbound.mode] || 'to get there'}`}</p>
    <p className="explore-relevance">{explanation}</p>
    {note && <p className={`explore-availability ${candidate.status === 'INFEASIBLE' ? 'is-infeasible' : ''}`}>{note}</p>}
    <label><input type="checkbox" checked={checked} disabled={compareDisabled} onChange={event => onCompare(event.target.checked)} /> Compare this destination</label>
    {safeLink(place.mapsUri) && <p><a href={safeLink(place.mapsUri)} target="_blank" rel="noreferrer">View on Google Maps ↗</a></p>}
    <details className="explore-details"><summary>Timing, checks & sources{candidate.reasons?.length ? ` (${candidate.reasons.length} checks)` : ''}</summary>
      <p>{place.address}</p>
      {candidate.explanation && candidate.explanation !== explanation && <p className="explore-original-evidence">{candidate.explanation}</p>}
      {!openEnded && <dl className="explore-travel-metrics">
        {!noNextCommitment && <div><dt>Travel to next commitment</dt><dd>{onward == null ? 'Unverified' : `${onward} min${modeText[back?.mode]?' '+modeText[back.mode]:''}${candidate.returnPlan?.timingVerified ? '' : ' (timing unverified)'}`}</dd></div>}
        <div><dt>Total travel</dt><dd>{noNextCommitment ? travel == null ? 'Unverified' : `${travel} min` : travel == null || onward == null ? 'Not fully verified' : `${travel + onward} min${candidate.returnPlan?.timingVerified ? '' : ' (partly unverified)'}`}</dd></div>
        <div><dt>Available visit</dt><dd>{candidate.availableVisitMinutes == null ? 'Unverified' : `${candidate.availableVisitMinutes} min — not a required duration`}</dd></div>
        <div><dt>Visit times</dt><dd>{time(candidate.visitStartsAt,timeZone)} – {time(candidate.visitEndsAt,timeZone)}</dd></div>
      </dl>}
      <p>{minimumVisitMinutes != null ? `Your minimum visit: ${minimumVisitMinutes} min.` : 'No minimum visit requested.'} {place.verifiedDuration ? `Documented required duration: ${place.verifiedDuration} (${place.durationSource}).` : 'Required activity duration is not known.'}</p>
      {candidate.returnPlan && <p>Leave by {time(candidate.returnPlan.latestDepartureAt,timeZone)}{!candidate.returnPlan.timingVerified && ' (unverified)'}; reach your commitment by {time(candidate.returnPlan.requiredArrivalAt,timeZone)}.</p>}
      {candidate.outbound && <p>Estimated arrival: {time(candidate.outbound.arrivalAt,timeZone)} · {candidate.outbound.distanceMeters} metres</p>}
      {candidate.reasons?.length > 0 && <ul>{candidate.reasons.map(reason => <li key={reason.code}>{reason.detail}</li>)}</ul>}
      {[...new Set([...(candidate.outbound?.warnings || []), ...(back?.warnings || [])])].map(warning => <p key={warning}>{warning}</p>)}
      <p>Opening-hours evidence: {candidate.openingHoursEvidence || 'See visit checks above'}. Classification: {openEnded ? candidate.suitability : candidate.status}.</p>
      <p>Google category: {place.primaryType || 'Unknown'}; supporting types: {(place.types || []).join(', ') || 'Unknown'}.</p>
      <p>Times shown in {timeZone || `${Intl.DateTimeFormat().resolvedOptions().timeZone} (device display timezone, not verified destination evidence)`}.</p>
    </details>
    {sources.length > 0 && <p className="explore-attribution">{attribution(sources)}</p>}
  </article>;
}
