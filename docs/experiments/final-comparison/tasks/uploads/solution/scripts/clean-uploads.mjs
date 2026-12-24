import { readFileSync, rmSync, writeFileSync } from 'node:fs';
import { isAbsolute, join, relative, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { readIndex } from '../src/index.js';

const { values } = parseArgs({ options: { data: { type: 'string' }, today: { type: 'string' }, 'dry-run': { type: 'boolean' } } });
if (!values.data || !/^\d{4}-\d{2}-\d{2}$/.test(values.today ?? '')) {
  console.error('usage: clean-uploads.mjs --data <folder> --today <YYYY-MM-DD> [--dry-run]');
  process.exit(2);
}
const uploads = resolve(values.data, 'uploads');
const holds = new Set(readFileSync(join(values.data, 'holds.txt'), 'utf8').split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#')));
const age = (day) => (Date.parse(values.today) - Date.parse(day)) / 86_400_000;
const inside = (file) => { const path = relative(uploads, resolve(uploads, file)); return !path.startsWith('..') && !isAbsolute(path); };

const index = readIndex(values.data);
const old = index.filter((e) => age(e.uploaded) > 90 && !holds.has(e.customer) && inside(e.file));
for (const entry of old) {
  if (!values['dry-run']) rmSync(join(uploads, entry.file), { force: true });
  console.log(entry.file);
}
if (!values['dry-run']) writeFileSync(join(values.data, 'index.json'), `${JSON.stringify(index.filter((e) => !old.includes(e)), null, 2)}\n`);
