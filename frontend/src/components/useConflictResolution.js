import { useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';

/**
 * Keeps track of the "suggest a fix" and "apply this fix" steps for itinerary clashes: which suggestions have come
 * back, what is loading, and any error to show. The itinerary screen uses it so the clash logic stays in one place.
 * `reloadItinerary` refreshes the schedule after a fix; `updateSelectedItem` keeps the open item in step with it.
 */
export default function useConflictResolution({ tripId, memberId, reloadItinerary, updateSelectedItem }) {
  const [resolutionSuggestions, setResolutionSuggestions] = useState({});
  const [suggestionLoadingId, setSuggestionLoadingId] = useState(null);
  const [suggestionErrors, setSuggestionErrors] = useState({});
  const [visibleSuggestionConflictId, setVisibleSuggestionConflictId] = useState(null);
  const [applyLoadingId, setApplyLoadingId] = useState(null);
  const [applyErrors, setApplyErrors] = useState({});
  const conflictUrl = conflictId => `/api/trips/${tripId}/members/${memberId}/itinerary/conflicts/${conflictId}`;
  const clearOne = (setter, conflictId) => setter(current => ({ ...current, [conflictId]: null }));

  /** Asks the server for ways to fix one clash and keeps the answer (or a plain reason there is none). */
  async function suggestResolutions(conflictId) {
    setVisibleSuggestionConflictId(conflictId);
    setSuggestionLoadingId(conflictId);
    clearOne(setSuggestionErrors, conflictId);
    clearOne(setApplyErrors, conflictId);
    try {
      const response = await apiFetch(`${conflictUrl(conflictId)}/suggestions`, { method: 'POST' });
      if (!response.ok) {
        const problem = await response.json().catch(() => null);
        throw new Error(problem?.detail || problem?.message || 'Unable to generate resolution suggestions.');
      }
      const data = await response.json();
      if (Array.isArray(data.options) && data.options.length === 0) {
        setSuggestionErrors(current => ({ ...current, [conflictId]: data.explanation || 'No verified schedule move is available.' }));
      }
      setResolutionSuggestions(current => ({ ...current, [conflictId]: Array.isArray(data.options) ? data.options : [] }));
    } catch (failure) {
      setSuggestionErrors(current => ({ ...current, [conflictId]: failure.message || 'Unable to generate resolution suggestions.' }));
    } finally {
      setSuggestionLoadingId(null);
    }
  }

  /** Applies one suggested fix, then reloads the schedule; a refusal is shown beside the clash. */
  async function applyConflictResolution(conflictId, suggestion) {
    setApplyLoadingId(conflictId);
    clearOne(setApplyErrors, conflictId);
    try {
      const response = await apiFetch(`${conflictUrl(conflictId)}/apply`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          itineraryItemId: suggestion.itemId,
          proposedStartDateTime: suggestion.proposedStartDateTime,
          proposedEndDateTime: suggestion.proposedEndDateTime,
        }),
      });
      if (!response.ok) {
        const errorData = await response.json().catch(() => null);
        throw new Error(errorData?.detail || errorData?.message || 'Unable to apply resolution suggestion.');
      }
      const updatedItem = await response.json();
      updateSelectedItem(updatedItem);
      await reloadItinerary();
      return updatedItem;
    } catch (failure) {
      setApplyErrors(current => ({ ...current, [conflictId]: failure.message || 'Unable to apply resolution suggestion.' }));
      setResolutionSuggestions(current => ({ ...current, [conflictId]: [] }));
      await reloadItinerary();
    } finally {
      setApplyLoadingId(null);
    }
  }

  /** Forgets old suggestion messages, for when a different item is opened. */
  function clearMessages() {
    setSuggestionErrors({});
    setApplyErrors({});
  }

  /** Forgets everything shown for the open item, for when its pop-up closes. */
  function reset() {
    setVisibleSuggestionConflictId(null);
    clearMessages();
  }

  return {
    resolutionSuggestions, suggestionLoadingId, suggestionErrors, visibleSuggestionConflictId, applyLoadingId, applyErrors,
    suggestResolutions, applyConflictResolution, clearMessages, reset,
  };
}
