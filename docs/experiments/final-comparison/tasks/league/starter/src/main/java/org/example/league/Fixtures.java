package org.example.league;

import java.util.ArrayList;
import java.util.List;

public final class Fixtures {
    private Fixtures() {}

    /** The pairs "home - away" that have no match yet. */
    public static List<String> open(List<String> teams, List<Match> matches) {
        List<String> open = new ArrayList<>();
        for (String home : teams) {
            for (String away : teams) {
                if (!home.equals(away) && matches.stream().noneMatch(m -> m.home().equals(home) && m.away().equals(away))) {
                    open.add(home + " - " + away);
                }
            }
        }
        return open;
    }
}
