import { useRef, useState } from 'react';
import { readReservation } from '../api/originApi.js';
import { meetingPointResolved } from '../utils/meetingPointState';
import { meetingSearchText } from '../utils/meetingSearchText.js';

export function useMeetingLookup(tripId, tab) {
  const { busy, commitment, context, contextLoading, requestVersion, invalidateRecommendations, loadContext } = tab;
  const [placeId, setPlaceId] = useState('');
  const [destinationChoices, setDestinationChoices] = useState([]);
  const [meetingPointQuery, setMeetingPointQuery] = useState('');
  const [meetingLookupStatus, setMeetingLookupStatus] = useState('IDLE');
  const [meetingLookupMessage, setMeetingLookupMessage] = useState('');
  const meetingLookupInFlight = useRef(false);
  const meetingCheckedFor = useRef(null);
  const meetingRequestedFor = useRef(null);

  async function findMeetingPoints() {
    if (!commitment || busy || contextLoading || meetingLookupInFlight.current || destinationChoices.length) return;
    const itemId = commitment.itineraryItemId;
    if (meetingPointResolved(context?.status, commitment)) return;
    if (meetingCheckedFor.current !== itemId) {
      loadContext(itemId, null, true);
      return;
    }
    meetingLookupInFlight.current = true;
    const version = requestVersion.current;
    setMeetingLookupStatus('LOADING');
    setMeetingLookupMessage('Finding matching meeting points…');
    try {
      let query = meetingPointQuery.trim();
      if (!query) {
        const reservation = await readReservation(tripId, itemId, {
          failure: 'Unable to read the booking’s meeting-point information.',
        });
        query = meetingSearchText(commitment, reservation?.structuredLocation);
      }
      if (version !== requestVersion.current) {
        meetingLookupInFlight.current = false;
        return;
      }
      if (query.length < 2) {
        meetingLookupInFlight.current = false;
        setMeetingLookupStatus('IDLE');
        setMeetingLookupMessage('This booking has no venue name to search by.');
        return;
      }
      invalidateRecommendations();
      loadContext(itemId, query);
    } catch (failure) {
      meetingLookupInFlight.current = false;
      if (version === requestVersion.current) {
        setMeetingLookupStatus('ERROR');
        setMeetingLookupMessage(`Meeting-point lookup failed: ${failure.message}`);
      }
    }
  }
  function reset() {
    meetingLookupInFlight.current = false;
    setMeetingPointQuery('');
    setMeetingLookupStatus('IDLE');
    setMeetingLookupMessage('');
    setPlaceId('');
    setDestinationChoices([]);
  }

  return {
    placeId, setPlaceId, destinationChoices, setDestinationChoices, meetingPointQuery, setMeetingPointQuery,
    meetingLookupStatus, setMeetingLookupStatus, meetingLookupMessage, setMeetingLookupMessage,
    meetingLookupInFlight, meetingCheckedFor, meetingRequestedFor, findMeetingPoints, reset,
  };
}
