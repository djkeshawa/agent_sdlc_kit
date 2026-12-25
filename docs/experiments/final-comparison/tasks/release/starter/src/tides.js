/** The next high tide after a time of the day, from a list such as ['05:10', '17:42']. */
export function nextHighTide(times, now) {
  return times.find((t) => t > now) ?? times[0];
}
