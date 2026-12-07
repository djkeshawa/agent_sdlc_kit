package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CalcTest {

    @ParameterizedTest
    @MethodSource("demo.Calc#samples")
    void doubles(int n) {
        assertEquals(n + n, Calc.twice(n));
    }
}
