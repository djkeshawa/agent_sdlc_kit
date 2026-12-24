# Import members from a CSV file

The regional office sends us a CSV file every month. Today somebody copies it in by hand.

Add `src/import.js` with `export function importMembers(text, members)`. `text` is the content of the file,
`members` is our list. It returns `{ members, added, updated, errors }`.

- The first line names the columns: `email`, `name` and `phone`, in any order, in capitals or not. `phone` may be missing.
  Columns we do not know are ignored.
- The file is ordinary CSV: a field can stand in double quotes and then hold commas, line breaks and doubled quotes.
  Files from Windows work too (`\r\n`, and the invisible mark U+FEFF that Excel puts at the start). Empty lines mean nothing.
- Spaces around a value do not count. The e-mail address says who it is, and capitals in it make no difference; we keep it in small letters.
- A person we know gets the new values. An empty field changes nothing: we never lose a phone number that way.
- If a person stands in the file twice, the later line wins, field by field, by the same rule.
- `added` and `updated` count people, not lines. `updated` counts only those of our members for whom something really changed.
- A line without an e-mail address, or without a name for a person who is new, is an error:
  `{ line, reason }` with the reason `email missing` or `name missing`. `line` is the number of the line in the file
  where the record starts, as a text editor shows it; the line with the column names is line 1. A line without an
  e-mail address gives only that error.
- With any error nothing is imported: `members` is our list as it was, `added` and `updated` are 0, and `errors` holds all errors
  in the order of the file.
- Our members keep their order, new ones follow in the order of the file. The list passed in is not changed.
