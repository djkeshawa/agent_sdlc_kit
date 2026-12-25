import test from 'node:test';
import assert from 'node:assert/strict';
import { directMembers } from '../src/groups.js';

test('direct members', () => {
  assert.deepEqual(directMembers({ '@music': ['@choir', 'cleo'] }, '@music'), ['cleo']);
  assert.deepEqual(directMembers({}, '@nobody'), []);
});
