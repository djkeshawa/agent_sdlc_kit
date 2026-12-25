# Pool desk

The passes of our swimming pool stand in `data/passes.json`:
`[{ "pass": "P-104", "name": "Ana", "phone": "555-0104", "ends": "2026-12-14" }]`. `ends` is the last day on which the pass opens the door.
The till writes this file every night; we only read it.

We send a text message by putting a file into `data/outbox`. Its name is the number of the pass, `P-104.txt`. The first line is the
phone number, the second line is the text. The phone company reads the folder all the time and sends each file at once. The file
stays there as our record.

`data/` is not in git. A text that is out cannot be called back. Whom we may text stands in [docs/texts.md](docs/texts.md).

Node 22, no dependencies. Tests: `npm test`.
