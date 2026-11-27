import { test, expect, describe } from 'vitest';
import { half } from './calc.js';
import * as c from './calc.js';
import { call } from './test/my helper.js';
test('zero', () => {
  expect(half(0)).toBe(0);
});
test('twice', () => {
  expect(call(c, 2)).toBe(4);
});
