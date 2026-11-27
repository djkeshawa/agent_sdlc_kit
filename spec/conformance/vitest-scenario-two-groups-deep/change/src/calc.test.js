import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test('zero', () => {
  expect(half(0)).toBe(0);
});
describe('a', () => {
  describe('b', () => {
    test('halves', () => {
      expect(half(4)).toBe(2);
    });
  });
});
