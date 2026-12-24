/** Sent once a week by the old mail service, which reads the date back. Do not change its text. */
export function overdueLetter({ name, title, due }) {
  return `Dear ${name},\n\n"${title}" was due on ${due}. Please bring it back.\n`;
}

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const PHONE = 'Questions? Call 011 555 0100.';

/** '2027-03-03' -> '3 March 2027' */
function inWords(day) {
  const [y, m, d] = day.split('-').map(Number);
  return `${d} ${MONTHS[m - 1]} ${y}`;
}

export function renewalLetter({ name, titles, until }) {
  return `Dear ${name},\n\nWe have renewed:\n${titles.map((t) => `- ${t}`).join('\n')}\n\nYou can keep them until ${inWords(until)}.\n\n${PHONE}\n`;
}

export function closureLetter({ name, branch, from, to, reason }) {
  const when = from === to ? `on ${inWords(from)}` : `from ${inWords(from)} to ${inWords(to)}`;
  return `Dear ${name},\n\nOur branch ${branch} is closed ${when}: ${reason}.\n\n${PHONE}\n`;
}
