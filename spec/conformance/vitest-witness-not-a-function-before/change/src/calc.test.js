import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { twice } from './calc.js';
test('zero', () => {
  expect(half(0)).toBe(0);
});
test('twice', () => {
  expect(twice(2)).toBe(4);
});
