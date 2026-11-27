import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { WANT } from './test/want.js';
test('four', () => {
  expect(half(4)).toBe(WANT);
});
