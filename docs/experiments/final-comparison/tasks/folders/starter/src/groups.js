/** The people who stand directly in a group, without those of the groups in it. */
export function directMembers(groups, name) {
  return (groups[name] ?? []).filter((member) => !member.startsWith('@'));
}
