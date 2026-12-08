package com.example.tally;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TallyTest {
    @Test
    void sumOfThreeNumbers() {
        Tally tally = new Tally();
        tally.add(2);
        tally.add(3);
        tally.add(7);
        assertEquals(12, tally.sum());
        assertEquals(3, tally.count());
    }

    @Test
    void largestOfThreeNumbers() {
        Tally tally = new Tally();
        tally.add(2);
        tally.add(7);
        tally.add(3);
        assertEquals(7, tally.largest());
    }

    @Test
    void aNewTallyIsEmpty() {
        assertTrue(new Tally().isEmpty());
        assertEquals("nothing was added", Report.line(new Tally()));
    }
}
