# Shared folders of the parish office

`src/groups.js` knows the groups. A group is written with an at sign: `{ '@choir': ['ana', 'ben'], '@music': ['@choir', 'cleo'] }`.
A group can have other groups as members.

Paths look like `/music/2026/easter`; the top folder is `/`. Days are written `2026-05-04`. Node 22, no dependencies. Tests: `npm test`.
