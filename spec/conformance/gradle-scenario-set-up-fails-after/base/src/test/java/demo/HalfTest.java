package demo;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HalfTest {
    @BeforeAll
    static void ready() {
        assertEquals(1, Calc.half(4));
    }

    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }
}
