package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void doublesThree() {
        assertEquals(7, Calc.twice(3));
    }
}
