package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void zero() {
        assertEquals(0, Calc.half(0));
    }
}
