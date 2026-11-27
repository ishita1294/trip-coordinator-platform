import { formatDayTime } from './dateFormat.js';
import { plainLimitMessage } from './plainLimitMessage.js';
import { debugOn } from './debugMode.js';

export const problemMessage = (data, fallback) => {
  const plainLimit = plainLimitMessage(data, { developer: debugOn() });
  if (plainLimit) return plainLimit;
  const message = data.detail || data.message || fallback;
  const retry = data.retryAt && new Date(data.retryAt);
  return retry && !Number.isNaN(retry.getTime()) ? `${message} Next eligible time: ${formatDayTime(retry.toISOString())}.` : message;
};
