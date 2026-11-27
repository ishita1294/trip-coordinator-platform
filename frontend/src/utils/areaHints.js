const sameName = name => String(name || '').trim().toLowerCase().replace(/\s+/g, ' ');

export function areaHints(places) {
  const groups = new Map();
  for (const place of places || []) {
    const key = sameName(place?.name);
    if (key) groups.set(key, [...(groups.get(key) || []), place]);
  }
  const hints = {};
  for (const group of groups.values()) {
    if (group.length < 2) continue;
    for (const place of group) if (place.areaName) hints[place.id] = place.areaName;
  }
  return hints;
}

const AREA_TYPES = new Set(['neighborhood', 'sublocality', 'sublocality_level_1', 'sublocality_level_2', 'sublocality_level_3',
  'sublocality_level_4', 'sublocality_level_5', 'colloquial_area']);

export const isAreaPlace = place => AREA_TYPES.has(place?.primaryType);

export function isNeighbourhood(place) {
  if (place?.primaryType) return AREA_TYPES.has(place.primaryType);
  return (place?.types || []).some(type => AREA_TYPES.has(type));
}
