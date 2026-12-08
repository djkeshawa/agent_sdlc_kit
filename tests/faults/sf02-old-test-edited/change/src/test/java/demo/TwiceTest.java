package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TwiceTest {

    @Test
    void doubles() {
        assertEquals(7, Calc.twice(3));
    }
}
