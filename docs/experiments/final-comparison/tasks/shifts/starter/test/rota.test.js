import test from 'node:test';
import assert from 'node:assert/strict';
import { onDuty, readRota } from '../src/rota.js';

const rota = readRota('Ada;2026-05-04T07:00;2026-05-04T15:00\nBen;2026-05-04T14:00;2026-05-04T22:00;cancelled\n');

test('reads a rota', () => {
  assert.deepEqual(rota[0], { nurse: 'Ada', start: '2026-05-04T07:00', end: '2026-05-04T15:00', cancelled: false });
  assert.equal(rota[1].cancelled, true);
});

test('on duty', () => {
  assert.deepEqual(onDuty(rota, '2026-05-04T14:30'), ['Ada']);
  assert.deepEqual(onDuty(rota, '2026-05-04T15:00'), []);
});
