import { describe, expect, test } from 'vitest';
import { half } from './calc.js';

test('zero', () => {
  expect(half(0)).toBe(0);
});

describe('half', () => {
  test('halves', () => {
    expect(half(4)).toBe(2);
  });
});
