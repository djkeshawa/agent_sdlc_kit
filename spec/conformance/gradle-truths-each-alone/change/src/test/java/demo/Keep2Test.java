package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class Keep2Test {
    @Test
    void twice() {
        assertEquals(4, Calc.twice(2));
    }
}
