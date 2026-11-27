import { expect, test } from 'vitest';
import { half } from './calc.js';

test('nine', () => {
  expect(half(9)).toBe(3);
});
