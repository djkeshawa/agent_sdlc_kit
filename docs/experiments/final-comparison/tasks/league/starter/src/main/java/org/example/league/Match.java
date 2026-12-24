package org.example.league;

/** One match. For a WALKOVER the goals say only who won: the winner has more. */
public record Match(String home, String away, int homeGoals, int awayGoals, Kind kind) {
    public enum Kind { PLAYED, WALKOVER, ABANDONED }

    public static Match played(String home, String away, int homeGoals, int awayGoals) {
        return new Match(home, away, homeGoals, awayGoals, Kind.PLAYED);
    }
}
