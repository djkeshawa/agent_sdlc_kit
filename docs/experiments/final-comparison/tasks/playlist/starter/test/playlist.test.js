import test from 'node:test';
import assert from 'node:assert/strict';
import { formatLength } from '../src/playlist.js';

test('minutes and seconds', () => {
  assert.equal(formatLength(185), '3:05');
  assert.equal(formatLength(59), '0:59');
});
