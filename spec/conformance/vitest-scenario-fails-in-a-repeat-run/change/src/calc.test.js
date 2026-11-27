import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
// counts its runs in the folder vitest runs in, the checkout after the change
const F = '.runs-of-halves';
test('zero', () => {
  expect(half(0)).toBe(0);
});
test('halves', () => {
  expect(half(4)).toBe(2);
  const n = existsSync(F) ? Number(readFileSync(F, 'utf8')) : 0;
  writeFileSync(F, String(n + 1));
  if (n === 2) throw new Error('fails in run ' + n + ' after the change');
});
