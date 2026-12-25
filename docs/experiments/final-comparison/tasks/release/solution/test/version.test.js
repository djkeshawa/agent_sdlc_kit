import test from 'node:test';
import assert from 'node:assert/strict';
import { VERSION } from '../src/version.js';

test('the version of this release', () => assert.equal(VERSION, '2.4.0'));
