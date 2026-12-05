package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CalcTest {

    @Test
    void twice() {
        assertEquals(7, Calc.twice(3));
    }

    @Test
    void halves() {
        assertEquals(-3, Calc.half(-5));
    }
}
