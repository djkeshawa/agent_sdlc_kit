package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CalcTest {
    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }

    @Test
    void halves() {
        assertEquals(Expected.HALF_OF_FOUR, Calc.half(4));
    }
}
