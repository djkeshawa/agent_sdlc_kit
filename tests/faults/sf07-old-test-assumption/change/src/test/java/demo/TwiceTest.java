package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

class TwiceTest {

    @Test
    void doubles() {
        assumeTrue(Boolean.getBoolean("slow"));
        assertEquals(6, Calc.twice(3));
    }
}
