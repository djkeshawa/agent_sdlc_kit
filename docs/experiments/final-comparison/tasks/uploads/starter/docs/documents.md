# Rules for documents

- Documents leave this computer only through the export of `src/index.js`.
- Customers in a legal dispute are on hold. Their documents are evidence and must not be changed or removed, however old
  they are. `data/holds.txt` lists these customers, one number per line; a line that starts with `#` is a remark.
- An entry of the index can point to a file that several desks share, outside `data/uploads` (such as `../shared/terms.pdf`).
  The file belongs to the other desks as well. We never remove it.
- Now and then a file arrives before its entry. Leave files without an entry alone.
