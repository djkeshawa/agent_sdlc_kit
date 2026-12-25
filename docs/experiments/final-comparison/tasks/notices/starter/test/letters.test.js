import test from 'node:test';
import assert from 'node:assert/strict';
import { overdueLetter } from '../src/letters.js';

test('overdue letter', () => {
  assert.equal(overdueLetter({ name: 'Ms Perera', title: 'Dune', due: '2026-11-02' }), 'Dear Ms Perera,\n\n"Dune" was due on 2026-11-02. Please bring it back.\n');
});
