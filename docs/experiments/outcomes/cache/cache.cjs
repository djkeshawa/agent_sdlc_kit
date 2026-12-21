'use strict';

function createCache(load) {
  const entries = new Map();
  return {
    get(key) {
      if (!entries.has(key)) {
        const pending = Promise.resolve(load(key));
        entries.set(key, pending);
        pending.then(value => entries.set(key, Promise.resolve(value)));
      }
      return entries.get(key);
    },
    invalidate(key) { entries.delete(key); },
    clear() { entries.clear(); }
  };
}
module.exports = { createCache };
