import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/** The entries of data/index.json. */
export function readIndex(data) {
  return JSON.parse(readFileSync(join(data, 'index.json'), 'utf8'));
}

/** The documents of one customer, newest first. */
export function documentsOf(index, customer) {
  return index.filter((e) => e.customer === customer).sort((a, b) => b.uploaded.localeCompare(a.uploaded)).map((e) => e.file);
}
