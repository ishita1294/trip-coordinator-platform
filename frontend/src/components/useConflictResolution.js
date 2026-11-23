import { useState } from 'react';
import { apiFetch } from '../api/authenticatedApi.js';

export default function useConflictResolution({ tripId, memberId, reloadItinerary, updateSelectedItem }) {
  const [resolutionSuggestions, setResolutionSuggestions] = useState({});
  const [suggestionLoadingId, setSuggestionLoadingId] = useState(null);
  const [suggestionErrors, setSuggestionErrors] = useState({});
  const [visibleSuggestionConflictId, setVisibleSuggestionConflictId] = useState(null);
  const [applyLoadingId, setApplyLoadingId] = useState(null);
  const [applyErrors, setApplyErrors] = useState({});
  const conflictUrl = conflictId => `/api/trips/${tripId}/members/${memberId}/itinerary/conflicts/${conflictId}`;
  const clearOne = (setter, conflictId) => setter(current => ({ ...current, [conflictId]: null }));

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

  function clearMessages() {
    setSuggestionErrors({});
    setApplyErrors({});
  }

  function reset() {
    setVisibleSuggestionConflictId(null);
    clearMessages();
  }

  return {
    resolutionSuggestions, suggestionLoadingId, suggestionErrors, visibleSuggestionConflictId, applyLoadingId, applyErrors,
    suggestResolutions, applyConflictResolution, clearMessages, reset,
  };
}
