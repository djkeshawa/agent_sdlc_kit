/** The records of a CSV text, each with the line of the file where it starts. */
function readCsv(text) {
  const records = [];
  let fields = [''];
  let line = 1;
  let start = 1;
  let quoted = false;
  let wasQuoted = false;
  const end = () => {
    if (fields.length > 1 || fields[0].trim() !== '' || wasQuoted) records.push({ line: start, fields });
    fields = [''];
    wasQuoted = false;
  };
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === '\n') line++;
    if (quoted) {
      if (c !== '"') fields[fields.length - 1] += c;
      else if (text[i + 1] === '"') { fields[fields.length - 1] += '"'; i++; } else quoted = false;
    } else if (c === '"' && fields.at(-1).trim() === '') {
      fields[fields.length - 1] = '';
      quoted = true;
      wasQuoted = true;
    } else if (c === ',') fields.push('');
    else if (c === '\n') { end(); start = line; } else if (c !== '\r') fields[fields.length - 1] += c;
  }
  end();
  return records;
}

export function importMembers(text, members) {
  const [header, ...rows] = readCsv(text.replace(/^\uFEFF/, ''));
  const columns = (header?.fields ?? []).map((name) => name.trim().toLowerCase());
  const known = new Set(members.map((m) => m.email.toLowerCase()));
  const people = new Map(members.map((m) => [m.email.toLowerCase(), { ...m }]));
  const errors = [];
  for (const { line, fields } of rows) {
    const value = (column) => (fields[columns.indexOf(column)] ?? '').trim();
    const email = value('email').toLowerCase();
    if (email === '') { errors.push({ line, reason: 'email missing' }); continue; }
    const person = people.get(email) ?? { email, name: '', phone: '' };
    if (value('name') === '' && person.name === '') { errors.push({ line, reason: 'name missing' }); continue; }
    people.set(email, { ...person, name: value('name') || person.name, phone: value('phone') || person.phone });
  }
  if (errors.length > 0) return { members: members.map((m) => ({ ...m })), added: 0, updated: 0, errors };
  const changed = members.filter((m) => {
    const now = people.get(m.email.toLowerCase());
    return now.name !== m.name || now.phone !== m.phone;
  });
  return { members: [...people.values()], added: people.size - known.size, updated: changed.length, errors };
}
