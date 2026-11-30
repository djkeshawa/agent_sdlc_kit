import { expect, test } from 'vitest';
import { half } from './calc.js';

test('zero', () => {
  expect(half(0)).toBe(0);
});
