# Rules for texts

- Some people do not want texts from us. `data/no-texts.txt` lists their phone numbers, one per line; a line that starts
  with `#` is a remark. No text goes to a number of this list, whatever it is about.
- A child's pass has a `guardian`, the phone number of the grown-up. The text goes to that number and never to the child's own.
- Nobody gets the same text twice. A file that is written again is sent again, so a pass that has a file in the outbox is left
  alone. A renewed pass gets a new number.
