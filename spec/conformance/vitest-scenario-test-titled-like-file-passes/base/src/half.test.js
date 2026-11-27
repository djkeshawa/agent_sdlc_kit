import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test('src/half.test.js', () => {
  expect(half(0)).toBe(0);
});
