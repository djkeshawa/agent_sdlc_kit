# Paid hours per nurse and week

Payroll types the hours in by hand and gets the nights wrong when the clocks change. Give them the numbers.

Add `src/pay.js` with `export function paidHours(shifts)`. It takes shifts as `readRota` returns them and
returns a list of `{ nurse, week, hours }`, for example `{ nurse: 'Ada', week: '2026-W19', hours: 7.5 }`.

- We pay the hours really worked, not the difference on the clock. In the night the clocks go forward a
  shift is an hour shorter than it looks, in the night they go back an hour longer.
- In the hour that comes twice in autumn, a start means the first of the two and an end means the second.
- A shift of more than 6 hours has an unpaid break of 30 minutes. One of exactly 6 hours has none.
- The paid time of each shift is rounded to the nearest quarter of an hour, halfway goes up. Then the shifts are added.
- A shift belongs with all its hours to the week in which it starts. Weeks are ISO weeks: Monday is the first
  day, and the year is the one of the ISO week.
- Cancelled shifts do not count. A nurse with no other shift in a week is not in the list for that week.
- The list is ordered by nurse, then by week. `hours` is a number.
- The shifts passed in stay as they are.
