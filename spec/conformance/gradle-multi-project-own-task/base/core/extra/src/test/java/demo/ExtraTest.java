package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ExtraTest {
    @Test
    void extra() {
        assertEquals(0, Calc.missing(0));
    }
}
