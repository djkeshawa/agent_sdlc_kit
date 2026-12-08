package demo;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TwiceTest {

    @Test
    void doublesPositive() {
        assertTrue(Calc.twice(3) > 0);
    }
}
