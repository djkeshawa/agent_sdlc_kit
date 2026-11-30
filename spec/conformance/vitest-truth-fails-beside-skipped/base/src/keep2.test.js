import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test.skip('zero', () => {
  expect(half(0)).toBe(0);
});
