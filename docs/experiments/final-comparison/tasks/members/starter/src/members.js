/** The member with this e-mail address, or undefined. */
export function findMember(members, email) {
  const wanted = email.trim().toLowerCase();
  return members.find((m) => m.email === wanted);
}

/** The list for the notice board: names only, in alphabetical order. */
export function noticeBoard(members) {
  return members.map((m) => m.name).sort((a, b) => a.localeCompare(b, 'en')).join('\n');
}
