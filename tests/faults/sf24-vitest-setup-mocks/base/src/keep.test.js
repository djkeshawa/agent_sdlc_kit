import { expect, test } from 'vitest';
import { twice } from './calc.js';

test('twice', () => {
  expect(twice(3)).toBe(6);
});
