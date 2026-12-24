const TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/;

/** Reads the rota: one shift per line, "nurse;start;end" with an optional ";cancelled". */
export function readRota(text) {
  return text.split('\n').filter((line) => line.trim() !== '').map((line) => {
    const [nurse, start, end, note] = line.split(';').map((part) => part.trim());
    if (!nurse || !TIME.test(start) || !TIME.test(end)) throw new Error(`cannot read: ${line}`);
    return { nurse, start, end, cancelled: note === 'cancelled' };
  });
}

/** The nurses on duty at a moment of the ward's clock. */
export function onDuty(shifts, moment) {
  return shifts.filter((s) => !s.cancelled && s.start <= moment && moment < s.end).map((s) => s.nurse).sort();
}
