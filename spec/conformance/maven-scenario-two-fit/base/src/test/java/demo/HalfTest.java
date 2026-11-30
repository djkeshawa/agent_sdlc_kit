package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class HalfTest {

    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }

    @Nested
    class Inner {
        @Test
        void zero() {
            assertEquals(0, Calc.half(0));
        }
    }
}
