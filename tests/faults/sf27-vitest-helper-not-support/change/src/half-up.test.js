import { expect, test } from 'vitest';
import { call } from './test-utils.js';

test('halvesUp', () => {
  expect(call('halfUp', 3)).toBe(2);
});
