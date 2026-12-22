exports.createCache = function (load) {
  const entries = new Map();
  return {
    get(key) {
      if (entries.has(key)) return entries.get(key);
      const value = new Promise(resolve => resolve(load(key)));
      entries.set(key, value);
      value.catch(() => {
        if (entries.get(key) === value) entries.delete(key);
      });
      return value;
    },
    invalidate(key) { entries.delete(key); },
    clear() { entries.clear(); }
  };
};
