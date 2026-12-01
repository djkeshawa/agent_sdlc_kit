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
    @DisplayName("halves a number")
    void halves() {
        assertEquals(2, Calc.half(4));
    }
}
