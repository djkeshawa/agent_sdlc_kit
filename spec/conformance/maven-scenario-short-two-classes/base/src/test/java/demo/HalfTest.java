package demo;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HalfTest {
    @ParameterizedTest
    @ValueSource(ints = {0})
    void zero(int n) {
        assertEquals(0, Calc.half(n));
    }

    @Nested
    class Inner {
        @ParameterizedTest
        @ValueSource(ints = {0})
        void zero(int n) {
            assertEquals(0, Calc.half(n));
        }
    }
}
