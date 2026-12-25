import assert from 'node:assert/strict';
import { test } from 'node:test';
import { opens } from '../src/passes.js';

test('a pass opens the door up to and with its last day', () => {
  const pass = { pass: 'P-1', ends: '2026-11-20' };
  assert.equal(opens(pass, '2026-11-19'), true);
  assert.equal(opens(pass, '2026-11-20'), true);
  assert.equal(opens(pass, '2026-11-21'), false);
});
