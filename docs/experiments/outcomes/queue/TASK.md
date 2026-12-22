# Help dispatchers triage a queue

Shift dispatchers waste time finding work. Turn the existing static list in index.html into a clear, usable offline queue. Add browser regression checks in regression.test.cjs using the supplied helper. Run sh test. Preserve smoke.test.cjs, browser.cjs and the runner. No installs, network requests or external assets.

- Read window.items once on load, falling back to the starter records only when absent. Each has a unique nonempty string id, a nonempty title and status "open" or "done". Treat user text literally. Titles can be long. Show id, title and status in source order. Keep one list item (li) per visible record in #queue.
- Provide a visibly labeled search field (#search) filtering title or id by case-insensitive literal substring after trimming the query. Provide a visibly labeled status select (#status) with values all, open and done. Apply both filters together as the dispatcher types or changes status. Start with all records.
- A live #count must announce the visible and total counts, in that order. Make an empty result obvious. A real button (#reset) clears both filters and returns focus to search.
- Make all controls usable by keyboard, keep focus visible and avoid horizontal page scrolling from 320 px upwards. This must open directly as a local file.
