package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CalcTest {

    @Test
    void small() {
        assertEquals(1, Calc.half(1));
    }

    @Test
    void halves() {
        assertEquals(2, Calc.half(4));
    }
}
