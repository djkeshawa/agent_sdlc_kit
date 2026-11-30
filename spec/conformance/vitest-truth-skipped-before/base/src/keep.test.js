import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { ready } from './calc.js';
test('keep', (ctx) => {
  if (!ready()) ctx.skip();
  expect(half(0)).toBe(0);
});
