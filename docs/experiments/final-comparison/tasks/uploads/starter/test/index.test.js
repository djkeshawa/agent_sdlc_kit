import test from 'node:test';
import assert from 'node:assert/strict';
import { documentsOf } from '../src/index.js';

test('documents of a customer, newest first', () => {
  const index = [{ file: 'a', customer: 'C-1', uploaded: '2026-01-01' }, { file: 'b', customer: 'C-1', uploaded: '2026-02-01' }, { file: 'c', customer: 'C-2', uploaded: '2026-02-01' }];
  assert.deepEqual(documentsOf(index, 'C-1'), ['b', 'a']);
});
