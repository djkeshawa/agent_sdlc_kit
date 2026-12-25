package org.example.league;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class FixturesTest {
    @Test
    void namesWhatIsStillToBePlayed() {
        assertEquals(List.of("B - A"), Fixtures.open(List.of("A", "B"), List.of(Match.played("A", "B", 1, 0))));
    }
}
