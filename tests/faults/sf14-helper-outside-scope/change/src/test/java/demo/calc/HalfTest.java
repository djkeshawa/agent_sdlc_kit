package demo.calc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HalfTest {

    @Test
    void halves() {
        assertEquals(-3, Calc.half(-5));
    }
}
