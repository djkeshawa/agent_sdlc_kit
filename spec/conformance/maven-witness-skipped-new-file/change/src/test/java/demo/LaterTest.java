package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

class LaterTest {

    @Disabled("not yet")
    @Test
    void later() {
        assertEquals(3, Calc.half(6));
    }
}
