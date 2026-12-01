package demo;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CalcTest {
    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }

    @Test
    void halves() {
        assertEquals(2, Calc.half(4));
    }
}
