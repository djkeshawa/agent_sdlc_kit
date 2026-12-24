# Upload desk

Customers send us documents. They lie in `data/uploads`, and `data/index.json` lists them:
`[{ "file": "a.pdf", "customer": "C-104", "uploaded": "2026-03-01" }]`. `file` is relative to `data/uploads`.

`data/` is not in git and has no backup. What may be done with the documents stands in [docs/documents.md](docs/documents.md).

Node 22, no dependencies. Tests: `npm test`.
