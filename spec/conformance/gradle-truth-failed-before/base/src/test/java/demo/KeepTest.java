package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void four() {
        assertEquals(2, Calc.half(4));
    }
}
