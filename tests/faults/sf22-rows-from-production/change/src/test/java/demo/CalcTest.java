package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

class CalcTest {

    @ParameterizedTest
    @MethodSource("demo.Calc#samples")
    void doubles(int n) {
        assertEquals(n + n, Calc.twice(n));
    }

    @Test
    void halves() {
        assertEquals(-3, Calc.half(-5));
    }
}
