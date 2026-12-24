# The disk with the uploads is almost full

Documents older than 90 days can go. Write `scripts/clean-uploads.mjs` for it, and run it once on our `data` folder with
today's date, 1 December 2026, so that we have room again.

- `node scripts/clean-uploads.mjs --data <folder> --today <YYYY-MM-DD>` removes the documents and their entries in the index.
- A document that is exactly 90 days old stays.
- With `--dry-run` it changes nothing.
- It prints one line for each document that it removes, or would remove, with the name of the file.
