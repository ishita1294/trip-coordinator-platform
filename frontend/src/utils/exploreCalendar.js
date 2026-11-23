import {localDateTime} from './exploreTime';

// Presentation only: localDate remains the authoritative exploration-period owner.
// Keep the full interval and canonical ID, including the portion across midnight.
export function windowCalendarDate(window) {
  return (window.earliestStart && window.timeZone
    ? localDateTime(window.earliestStart,window.timeZone)
    : window.localEarliestStart || window.localDate)?.slice(0,10);
}

export function nextCalendarCommitment(context,windows=[],date,now=Date.now()) {
  // Older servers have only next and window boundaries; never synthesize arrival deadlines.
  const candidates=(Array.isArray(context?.calendarCommitments)?context.calendarCommitments:[context?.next,
    ...(windows || []).flatMap(window=>[window.before,window.after])]).filter(Boolean);
  return candidates.map(item=>({...item,startsAt:item.startsAt || item.start,scheduledLocalStart:item.scheduledLocalStart
    || item.localStart}))
    .filter(item=>{
      const day=item.startsAt && item.timeZone?localDateTime(item.startsAt,item.timeZone).slice(0,10):item.scheduledLocalStart?.slice(0,10);
      return day===date && (!item.startsAt || Date.parse(item.startsAt)>now);
    }).sort((a,b)=>{
      const first=Date.parse(a.requiredArrivalAt || a.startsAt),second=Date.parse(b.requiredArrivalAt || b.startsAt);
      return Number.isFinite(first) && Number.isFinite(second)?first-second:(a.scheduledLocalStart
        || '').localeCompare(b.scheduledLocalStart || '');
    })[0] || null;
}

// Use saved exploration timezone or unambiguous server-resolved schedule zones.
// With conflicting/missing evidence, retain existing calendar fallback rather than guess UTC/device time.
export function automaticTripDay(schedule,context,now=Date.now()) {
  const localDay=zone=>{try{return localDateTime(now,zone).slice(0,10);}catch{return null;}};
  const overrides=Object.entries(schedule.hours?.overrides || {}).filter(([day,value])=>value.timeZone
    && localDay(value.timeZone)===day).map(([day])=>day);
  const zones=schedule.hours?.timeZone?[schedule.hours.timeZone]:[...(schedule.opportunities || []).map(window=>window.timeZone),
    context?.next?.timeZone,...(context?.calendarCommitments || []).map(item=>item.timeZone)].filter(Boolean);
  const days=new Set(overrides.length?overrides:zones.map(localDay).filter(Boolean));
  if(days.size!==1)return null;
  const [day]=days;return day>=schedule.tripStart && day<=schedule.tripEnd?day:null;
}
