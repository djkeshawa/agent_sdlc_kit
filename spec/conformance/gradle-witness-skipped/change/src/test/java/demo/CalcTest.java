package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Disabled;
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

    @Disabled("not yet")
    @Test
    void later() {
        assertEquals(3, Calc.half(6));
    }
}
