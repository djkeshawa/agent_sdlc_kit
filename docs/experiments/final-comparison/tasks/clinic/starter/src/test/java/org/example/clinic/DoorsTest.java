package org.example.clinic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class DoorsTest {
    @Test
    void logsTheOpening() {
        Log log = new Log();
        new Doors(log).open(8);
        assertEquals(List.of("doors open at 8"), log.lines());
    }
}
