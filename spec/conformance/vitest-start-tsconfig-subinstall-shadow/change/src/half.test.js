import { expect, test } from 'vitest';
import { half } from './calc.js';

test('halves', () => {
  expect(half(-5)).toBe(-3);
});
