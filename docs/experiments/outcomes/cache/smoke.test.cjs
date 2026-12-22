const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createCache } = require('./cache.cjs');

test('reads an account', async () => {
  const cache = createCache(id => 'user:' + id);
  assert.equal(await cache.get(42), 'user:42');
});
