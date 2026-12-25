/** All groups a person is in, also through other groups. */
function groupsOf(groups, person) {
  const found = new Set();
  const look = (member) => {
    for (const [name, members] of Object.entries(groups)) {
      if (members.includes(member) && !found.has(name)) {
        found.add(name);
        look(name);
      }
    }
  };
  look(person);
  return found;
}

/** '/a/b' -> ['/', '/a', '/a/b'] */
function foldersTo(path) {
  const parts = path.split('/').filter(Boolean);
  return ['/', ...parts.map((_, i) => `/${parts.slice(0, i + 1).join('/')}`)];
}

export function mayOpen({ rules, groups }, person, path, day) {
  const mine = groupsOf(groups, person);
  const rank = (who) => (who === person ? 0 : mine.has(who) ? 1 : who === 'everyone' ? 2 : -1);
  let answer = false;
  for (const folder of foldersTo(path)) {
    const here = rules.filter((r) => r.path === folder && rank(r.who) >= 0 && !(r.until && r.until < day));
    if (here.length === 0) continue;
    const best = Math.min(...here.map((r) => rank(r.who)));
    const first = here.filter((r) => rank(r.who) === best);
    answer = first.every((r) => r.allow);
    if (first.some((r) => r.final && r.allow === answer)) return answer;
  }
  return answer;
}
