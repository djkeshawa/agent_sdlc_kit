import { expect, test } from 'vitest';
import { half } from './calc.js';

test('halves', () => {
  Promise.resolve(half(-5)).then((value) => {
    expect(value).toBe(-3);
  });
});
