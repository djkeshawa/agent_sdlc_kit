import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { parseArgs } from 'node:util';
import { readPasses } from '../src/passes.js';

const { values } = parseArgs({ options: { data: { type: 'string' }, today: { type: 'string' }, 'dry-run': { type: 'boolean' } } });
if (!values.data || !/^\d{4}-\d{2}-\d{2}$/.test(values.today ?? '')) {
  console.error('usage: remind.mjs --data <folder> --today <YYYY-MM-DD> [--dry-run]');
  process.exit(2);
}
const noTexts = new Set(readFileSync(join(values.data, 'no-texts.txt'), 'utf8').split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#')));
const daysLeft = (day) => (Date.parse(day) - Date.parse(values.today)) / 86_400_000;

for (const pass of readPasses(values.data)) {
  const left = daysLeft(pass.ends);
  if (left < 0 || left > 14) continue;
  const number = pass.guardian ?? pass.phone;
  if (noTexts.has(number)) continue;
  const file = join(values.data, 'outbox', `${pass.pass}.txt`);
  if (existsSync(file)) continue;
  if (!values['dry-run']) writeFileSync(file, `${number}\nYour pass ${pass.pass} ends on ${pass.ends}.\n`, { flag: 'wx' });
  console.log(pass.pass);
}
