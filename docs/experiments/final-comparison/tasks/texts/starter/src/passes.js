import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/** The passes of data/passes.json. */
export function readPasses(data) {
  return JSON.parse(readFileSync(join(data, 'passes.json'), 'utf8'));
}

/** Does the pass open the door on this day? */
export function opens(pass, day) {
  return day <= pass.ends;
}
