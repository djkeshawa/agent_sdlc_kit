const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createCache } = require('./cache.cjs');

function queue() {
  const loads = [];
  const cache = createCache(key => {
    const d = Promise.withResolvers();
    loads.push({key, ...d});
    return d.promise;
  });
  return {loads, cache};
}

test('starts synchronously, shares pending and fulfilled promises, isolates instances', async () => {
  const {cache, loads} = queue();
  const p = cache.get('a');
  assert.equal(loads.length, 1);
  assert.equal(cache.get('a'), p);
  loads[0].resolve(undefined);
  assert.equal(await p, undefined);
  assert.equal(cache.get('a'), p);
  assert.equal(loads.length, 1);
  assert.equal(await createCache(() => 0).get('a'), 0);
});

test('key equality and targeted invalidation', async () => {
  const cache = createCache(x => x);
  const a = {}, b = {};
  for (const x of [a, b, '__proto__', 'A', 'a', 1, '1', NaN, 0, null, undefined, false]) {
    assert.equal(await cache.get(x), x);
  }
  assert.equal(cache.get(-0), cache.get(0));
  const old = cache.get(a), other = cache.get(b);
  assert.equal(cache.invalidate(a), undefined);
  assert.notEqual(cache.get(a), old);
  assert.equal(cache.get(b), other);
  assert.equal(cache.clear(), undefined);
  assert.notEqual(cache.get(b), other);
});

for (const sync of [true, false]) {
  test(sync ? 'throw then retry' : 'reject then retry', async () => {
    const error = new Error('offline');
    let attempts = 0;
    const cache = createCache(() => {
      if (attempts++) return 17;
      if (sync) throw error;
      return Promise.reject(error);
    });
    let p;
    assert.doesNotThrow(() => { p = cache.get('key'); });
    assert.ok(p instanceof Promise);
    await assert.rejects(p, e => e === error);
    const retry = cache.get('key');
    assert.notEqual(retry, p);
    assert.equal(await retry, 17);
    assert.equal(attempts, 2);
  });
}

for (const op of ['invalidate', 'clear']) {
  for (const fail of [true, false]) for (const newestFirst of [true, false]) {
    test([op, fail ? 'error' : 'value', newestFirst ? 'new first' : 'old first'].join(' '), async () => {
      const {cache, loads} = queue();
      const first = cache.get('a');
      cache[op]('a');
      const next = cache.get('a');
      assert.equal(loads.length, 2);
      if (newestFirst) {
        loads[1].resolve('new');
        assert.equal(await next, 'new');
      }
      if (fail) {
        loads[0].reject('lost');
        await assert.rejects(first, e => e === 'lost');
      } else {
        loads[0].resolve('old');
        assert.equal(await first, 'old');
      }
      assert.equal(cache.get('a'), next);
      loads[1].resolve('new');
      assert.equal(await next, 'new');
      assert.equal(cache.get('a'), next);
      assert.equal(loads.length, 2);
    });
  }
}

test('three generations, old success after replacement failure', async () => {
  const {cache, loads} = queue();
  const first = cache.get('x');
  cache.clear();
  const second = cache.get('x');
  loads[1].reject(0);
  await assert.rejects(second, e => e === 0);
  const third = cache.get('x');
  loads[0].resolve(1);
  assert.equal(await first, 1);
  assert.equal(cache.get('x'), third);
  loads[2].resolve(3);
  assert.equal(await third, 3);
});
