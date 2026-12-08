package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TwiceTest {

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void doubles(int n) {
        assertEquals(n + n, Calc.twice(n));
    }
}
