import { describe, expect, test } from 'vitest';
import { half } from './calc.js';

test('zero', () => {
  expect(half(0)).toBe(0);
});

test.skip('nine', () => {
  expect(half(9)).toBe(3);
});
