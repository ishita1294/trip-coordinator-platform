import { formatTime } from './dateFormat.js';

export function plainLimitMessage(data, { developer = false, zone } = {}) {
  if (data?.code !== 'GOOGLE_HOURLY_LIMIT') return null;
  const retry = data.retryAt && new Date(data.retryAt);
  const known = retry && !Number.isNaN(retry.getTime());
  const clock = known ? formatTime(retry, { zone }) : '';
  const plain = known ? `Too many searches this hour. Try again after ${clock}.` : 'Too many searches this hour. Try again a little later.';
  return developer && data.detail ? `${plain} (${data.detail})` : plain;
}

export function searchStoppedByLimit(result) {
  const usage = result?.discovery?.usage;
  return Boolean(usage && usage.hourlyLimit > 0 && usage.hourlyCalls >= usage.hourlyLimit);
}
