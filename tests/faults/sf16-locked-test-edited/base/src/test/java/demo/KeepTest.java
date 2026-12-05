package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void doublesThree() {
        assertEquals(6, Calc.twice(3));
    }
}
