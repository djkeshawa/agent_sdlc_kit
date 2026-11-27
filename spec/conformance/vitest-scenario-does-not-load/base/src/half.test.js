import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import { twice } from './twice.js';
test('zero', () => {
  expect(twice(0)).toBe(0);
});
