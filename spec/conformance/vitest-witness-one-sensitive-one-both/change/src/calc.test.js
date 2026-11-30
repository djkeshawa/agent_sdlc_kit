import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test('zero', () => {
  expect(half(0)).toBe(0);
});
test('halves', () => {
  expect(half(4)).toBe(2);
});
test('one', () => {
  expect(half(1)).toBe(0);
});
