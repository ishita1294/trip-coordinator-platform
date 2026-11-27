export function windowCommitment(window) {
  return window && Object.prototype.hasOwnProperty.call(window, 'constrainingCommitment') ? window.constrainingCommitment : window?.after;
}

export const effectiveModes = input => ({
  repositioning: input.repositioningMode || input.mode,
  exploration: input.mode,
  onward: input.onwardMode || input.mode,
});
export const sameModes = (first, second) => first && second && ['repositioning', 'exploration', 'onward'].every(leg => first[leg] === second[leg]);

export function verifyModes(actual, input) {
  if (actual ? !sameModes(actual, effectiveModes(input)) : input.repositioningMode || input.onwardMode)
    throw new Error('Journey modes were not verified by the backend. Refresh using a compatible backend before relying on this plan.');
}
