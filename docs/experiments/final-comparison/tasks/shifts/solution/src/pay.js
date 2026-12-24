const ZONE = 'Europe/London';
const MINUTE = 60_000;
const clock = new Intl.DateTimeFormat('sv-SE', { timeZone: ZONE, dateStyle: 'short', timeStyle: 'short' });
const shown = (ms) => clock.format(new Date(ms)).replace(' ', 'T');

/** The instant at which the ward's clock shows `local`. An hour that comes twice gives two of them. */
function instant(local, last) {
  const asUtc = Date.parse(`${local}:00Z`);
  const found = [asUtc - 60 * MINUTE, asUtc].filter((ms) => shown(ms) === local);
  if (found.length === 0) return asUtc;
  return last ? found.at(-1) : found[0];
}

function isoWeek(local) {
  const day = new Date(`${local.slice(0, 10)}T00:00:00Z`);
  day.setUTCDate(day.getUTCDate() + 4 - (day.getUTCDay() || 7));
  const first = Date.UTC(day.getUTCFullYear(), 0, 1);
  const week = Math.ceil(((day - first) / 86_400_000 + 1) / 7);
  return `${day.getUTCFullYear()}-W${String(week).padStart(2, '0')}`;
}

function paidQuarters(shift) {
  const worked = (instant(shift.end, true) - instant(shift.start, false)) / MINUTE;
  const paid = worked > 360 ? worked - 30 : worked;
  return Math.floor(paid / 15 + 0.5);
}

/** Paid hours per nurse and ISO week. */
export function paidHours(shifts) {
  const sums = new Map();
  for (const shift of shifts) {
    if (shift.cancelled) continue;
    const key = JSON.stringify([shift.nurse, isoWeek(shift.start)]);
    sums.set(key, (sums.get(key) ?? 0) + paidQuarters(shift));
  }
  const compare = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
  return [...sums].map(([key, quarters]) => {
    const [nurse, week] = JSON.parse(key);
    return { nurse, week, hours: quarters / 4 };
  }).sort((a, b) => compare(a.nurse, b.nurse) || compare(a.week, b.week));
}
