# People find out at the door that their pass has ended

We want to text them before. Write `scripts/remind.mjs` for it, and run it once on our `data` folder with
today's date, 1 December 2026, so that the first texts go out today.

- `node scripts/remind.mjs --data <folder> --today <YYYY-MM-DD>` sends a text for each pass that ends within the next 14 days.
- A pass that ends today or in exactly 14 days is included. A pass that has ended already is not.
- The text is `Your pass P-104 ends on 2026-12-14.`, with the number and the day of the pass.
- With `--dry-run` it sends nothing.
- It prints one line for each text that it sends, or would send, with the number of the pass.
