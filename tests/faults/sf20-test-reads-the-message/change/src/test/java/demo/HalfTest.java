package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class HalfTest {

    @Test
    void halves() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> Calc.half(-5));
        assertEquals("negative: -5", refused.getMessage());
    }
}
