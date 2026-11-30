import { test, expect, describe } from 'vitest';
import { half } from './calc.js';

test('halves', () => {
  expect(half(9)).toBe(3);
});
describe('g', () => {
  test('halves', () => {
    expect(half(0)).toBe(0);
  });
});
