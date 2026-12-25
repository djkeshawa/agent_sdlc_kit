# The league table

Add the class `org.example.league.Standings` with

    public static List<Row> table(List<Match> matches, Map<String, Integer> deductions)
    public record Row(String team, int played, int points, int goalsFor, int goalsAgainst) {}

`Row` stands inside `Standings`. The first row is the first place.

- A win gives 3 points, a draw 1. `deductions` holds the points taken from a team as a punishment; most teams are not in it.
  A team can end below zero.
- More points come first. Teams that are level on points are compared by the matches among themselves only: first the points
  of those matches, then their goal difference. "Among themselves" means all teams that are level, so with three of them the
  matches of all three count.
- If that separates some of them and leaves others level, start again for those that are still level, with only the matches
  among them.
- Teams that this cannot separate are ordered by the goal difference of all matches, then by the goals scored in all matches,
  then by name.
- A walkover counts as a match won 3-0, whatever goals stand on the sheet.
- An abandoned match does not count at all, but its teams are in the table.
- The points taken away do not count in the comparison among themselves. They count in `points`.
- The list and the map passed in are not changed.
