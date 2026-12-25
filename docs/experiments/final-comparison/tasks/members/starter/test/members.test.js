import test from 'node:test';
import assert from 'node:assert/strict';
import { findMember, noticeBoard } from '../src/members.js';

const members = [{ email: 'zoe@club.test', name: 'Zoe Hart', phone: '' }, { email: 'al@club.test', name: 'Al Reed', phone: '555 01' }];

test('finds a member', () => assert.equal(findMember(members, ' AL@club.test ').name, 'Al Reed'));
test('notice board', () => assert.equal(noticeBoard(members), 'Al Reed\nZoe Hart'));
