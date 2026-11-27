import { describe, expect, test } from 'vitest';
import { half } from './calc.js';

test.skip('later', () => {
  expect(half(6)).toBe(3);
});
