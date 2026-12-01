package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void nine() {
        assertEquals(3, Calc.half(9));
    }
}
