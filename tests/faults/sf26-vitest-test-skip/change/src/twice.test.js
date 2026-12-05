import { expect, test } from 'vitest';
import { twice } from './calc.js';

test.skip('twice', () => {
  expect(twice(3)).toBe(6);
});
