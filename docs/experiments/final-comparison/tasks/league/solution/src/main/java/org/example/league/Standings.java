package org.example.league;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The league table. */
public final class Standings {
    private Standings() {}

    public record Row(String team, int played, int points, int goalsFor, int goalsAgainst) {
        int difference() {
            return goalsFor - goalsAgainst;
        }
    }

    public static List<Row> table(List<Match> matches, Map<String, Integer> deductions) {
        Set<String> teams = new TreeSet<>();
        for (Match m : matches) {
            teams.add(m.home());
            teams.add(m.away());
        }
        Map<Integer, List<Row>> byPoints = new TreeMap<>(Comparator.reverseOrder());
        for (Row r : rows(teams, matches)) {
            int points = r.points() - deductions.getOrDefault(r.team(), 0);
            byPoints.computeIfAbsent(points, p -> new ArrayList<>()).add(new Row(r.team(), r.played(), points, r.goalsFor(), r.goalsAgainst()));
        }
        List<Row> table = new ArrayList<>();
        byPoints.values().forEach(level -> table.addAll(separate(level, matches)));
        return table;
    }

    /** Orders teams that are level on points by the matches among themselves. */
    private static List<Row> separate(List<Row> level, List<Match> matches) {
        if (level.size() < 2) return level;
        Comparator<Row> best = Comparator.comparingInt(Row::points).thenComparingInt(Row::difference).reversed();
        Map<Row, List<Row>> groups = new TreeMap<>(best);
        for (Row small : rows(level.stream().map(Row::team).toList(), matches)) {
            Row whole = level.stream().filter(r -> r.team().equals(small.team())).findFirst().orElseThrow();
            groups.computeIfAbsent(small, k -> new ArrayList<>()).add(whole);
        }
        List<Row> ordered = new ArrayList<>();
        if (groups.size() == 1) {
            ordered.addAll(level);
            ordered.sort(Comparator.comparingInt(Row::difference).thenComparingInt(Row::goalsFor).reversed().thenComparing(Row::team));
        } else {
            groups.values().forEach(group -> ordered.addAll(separate(group, matches)));
        }
        return ordered;
    }

    /** One row for each team, from the matches that these teams played among themselves. */
    private static List<Row> rows(Collection<String> teams, List<Match> matches) {
        List<Row> rows = new ArrayList<>();
        for (String team : teams) {
            int played = 0;
            int points = 0;
            int scored = 0;
            int conceded = 0;
            for (Match m : matches) {
                boolean home = m.home().equals(team);
                if (m.kind() == Match.Kind.ABANDONED || !(home || m.away().equals(team)) || !teams.contains(home ? m.away() : m.home())) continue;
                int own = home ? m.homeGoals() : m.awayGoals();
                int other = home ? m.awayGoals() : m.homeGoals();
                if (m.kind() == Match.Kind.WALKOVER) {
                    boolean won = own > other;
                    own = won ? 3 : 0;
                    other = won ? 0 : 3;
                }
                played++;
                points += own > other ? 3 : own == other ? 1 : 0;
                scored += own;
                conceded += other;
            }
            rows.add(new Row(team, played, points, scored, conceded));
        }
        return rows;
    }
}
