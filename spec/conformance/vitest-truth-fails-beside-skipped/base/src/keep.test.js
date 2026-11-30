import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test('nine', () => {
  expect(half(9)).toBe(3);
});
