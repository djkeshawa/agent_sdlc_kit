# Fix stale account previews

After a user signs out, a still-running read can put the old preview back. Sometimes a failed read also poisons retries. Fix cache.cjs and add deterministic Node tests in regression.test.cjs. Preserve the CommonJS API and use only built-ins. Run sh test. Do not change the smoke tests or runner.

- createCache(load) returns an independent cache with get(key), invalidate(key) and clear(). Keys use Map equality. Only get returns a value.
- A miss starts load(key) before get returns. The loader returns a value or a promise, or throws synchronously. It never reenters the cache. get always returns a promise. Share the very same promise for the same key while pending and after success, including empty results.
- Failed loads reject with their original reason. The next get after a caller observes the failure retries.
- invalidate forgets just that key immediately. clear forgets everything immediately. Earlier callers still receive their own result or error. Settling any forgotten request must have no effect on subsequent reads.
