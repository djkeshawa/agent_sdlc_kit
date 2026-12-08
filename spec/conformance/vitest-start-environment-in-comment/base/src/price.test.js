// @vitest-environment repo
import { expect, test } from 'vitest';
import { price } from './price.js';

test('price is the number times the rate', () => {
  expect(price(2)).toBe(4);
});
