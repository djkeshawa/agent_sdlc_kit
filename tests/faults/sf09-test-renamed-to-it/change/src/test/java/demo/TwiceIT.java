package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TwiceIT {

    @Test
    void doubles() {
        assertEquals(6, Calc.twice(3));
    }
}
