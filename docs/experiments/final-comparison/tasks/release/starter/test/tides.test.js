import test from 'node:test';
import assert from 'node:assert/strict';
import { nextHighTide } from '../src/tides.js';
import { VERSION } from '../src/version.js';

test('next high tide', () => {
  assert.equal(nextHighTide(['05:10', '17:42'], '06:00'), '17:42');
  assert.equal(nextHighTide(['05:10', '17:42'], '20:00'), '05:10');
});
test('the version has three parts', () => assert.match(VERSION, /^\d+\.\d+\.\d+$/));
