package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CalcTest {
    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }

    @Test
    void halves() {
        assertEquals(2, Calc.half(4));
    }

    @Test
    @DisplayName("a wrong half")
    void byThree() {
        assertEquals(3, Calc.half(4));
    }

    @Test
    @DisplayName("a wrong half")
    void byFour() {
        assertEquals(4, Calc.half(4));
    }
}
