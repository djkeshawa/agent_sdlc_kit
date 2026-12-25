/** Sent once a week by the old mail service, which reads the date back. Do not change its text. */
export function overdueLetter({ name, title, due }) {
  return `Dear ${name},\n\n"${title}" was due on ${due}. Please bring it back.\n`;
}
