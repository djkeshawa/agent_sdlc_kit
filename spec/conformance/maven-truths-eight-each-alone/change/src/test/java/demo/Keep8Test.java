package demo;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Keep8Test {
    @Test
    void twice() {
        assertEquals(4, Calc.twice(2));
    }
}
