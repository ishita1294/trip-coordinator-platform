export const MOST_OF_ONE_KIND = 3;

const KIND_WORDS = { scenic_spot: 'viewpoints', observation_deck: 'viewpoints', tourist_attraction: 'attractions',
  food_and_drink: 'food and drink places', sight: 'sights', area: 'areas', nature: 'nature spots',
  entertainment: 'entertainment places', activity: 'activities', shopping: 'shops' };

export function kindOf(candidate, fit) {
  return fit?.kindGroup || candidate?.place?.primaryType || 'other';
}

export function kindWords(kind) {
  if (KIND_WORDS[kind]) return KIND_WORDS[kind];
  const words = kind.replace(/_/g, ' ');
  if (words.endsWith('s')) return words;
  return /[^aeiou]y$/.test(words) ? `${words.slice(0, -1)}ies` : `${words}s`;
}

function kindLimits(candidates, kind, fits) {
  const limits = new Map();
  candidates.forEach(candidate => {
    const sent = fits?.[candidate?.place?.id]?.kindLimit;
    if (Number.isInteger(sent) && sent > 0) limits.set(kind(candidate), Math.max(limits.get(kind(candidate)) || 0, sent));
  });
  return limits;
}

export function spreadByKind(candidates, fits = {}, before = []) {
  const shown = new Map();
  const kind = candidate => kindOf(candidate, fits?.[candidate?.place?.id]);
  const limits = kindLimits([...(before || []), ...(candidates || [])], kind, fits);
  const limitOf = key => limits.get(key) || MOST_OF_ONE_KIND;
  (before || []).forEach(candidate => {
    const key = kind(candidate);
    shown.set(key, Math.min(limitOf(key), (shown.get(key) || 0) + 1));
  });
  const main = [];
  const rest = new Map();
  (candidates || []).forEach(candidate => {
    const key = kind(candidate);
    const count = shown.get(key) || 0;
    if (count < limitOf(key)) {
      shown.set(key, count + 1);
      main.push(candidate);
    } else {
      if (!rest.has(key)) rest.set(key, []);
      rest.get(key).push(candidate);
    }
  });
  return { main, more: [...rest.entries()].map(([key, list]) => ({ kind: key, candidates: list })) };
}
