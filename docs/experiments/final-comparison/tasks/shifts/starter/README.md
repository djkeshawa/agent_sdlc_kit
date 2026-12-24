# Ward rota

Shifts of the nurses of one hospital in Manchester. `src/rota.js` reads the rota file, other modules use it.

- Times in the rota are what the clock on the ward shows (time zone Europe/London), written `2026-05-04T07:00`, with no offset.
- No runtime dependencies. Node 22. Tests: `npm test`.
