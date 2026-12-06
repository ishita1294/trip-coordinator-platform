export const STOP_LABEL = 'Explore stop';
export const UNNAMED_STOP_LABEL = 'Place from Explore';
export const PREVIOUS = 'your previous stop';
export const NEXT = 'your next stop';

/** The title to show for a booking edge; an Explore stop shows its looked-up name, or the fallback while there is none. */
export function stopTitle(edge, names, fallback) {
  if (!edge) return '';
  if (edge.title !== STOP_LABEL) return edge.title;
  return names[edge.itineraryItemId] || fallback;
}

/** A place name that is really the stored stop label stands for the stop before the window; show its looked-up name instead. */
export function stopPlace(name, itemId, names) {
  return name === STOP_LABEL ? names[itemId] || PREVIOUS : name;
}
