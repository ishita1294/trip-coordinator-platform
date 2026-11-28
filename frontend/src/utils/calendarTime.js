import { formatDayTime, formatTime } from './dateFormat.js';

export const time = (value, zone, options = {}) =>
  options.hour && !options.month && !options.day ? formatTime(value, { zone }) : formatDayTime(value, { zone });

export const calendarTime = (instant, local, zone, options = {}) =>
  instant ? time(instant, zone, options) : local ? time(local, null, options) : 'Unknown';
