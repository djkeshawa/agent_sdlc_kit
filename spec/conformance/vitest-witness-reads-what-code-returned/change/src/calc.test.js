import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { find } from './calc.js';
test('zero', () => {
  expect(half(0)).toBe(0);
});
test('twice', () => {
  expect(find().n).toBe(4);
});
