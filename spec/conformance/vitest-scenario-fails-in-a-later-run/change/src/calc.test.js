import { test, expect } from 'vitest';
import { half } from './calc.js';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';

// counts its runs in the folder vitest runs in, the checkout after the change
const RUNS = '.runs-of-halves';

test('zero', () => {
  expect(half(0)).toBe(0);
});
test('halves', () => {
  expect(half(4)).toBe(2);
  const n = existsSync(RUNS) ? Number(readFileSync(RUNS, 'utf8')) : 0;
  writeFileSync(RUNS, String(n + 1));
  if (n >= 1) throw new Error('fails from its second run after the change on');
});
