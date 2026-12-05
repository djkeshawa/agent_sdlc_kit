package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class HalfTest {

    @Test
    void halves() {
        IntUnaryOperator half = n -> Math.floorDiv(n, 2);
        assertEquals(-3, half.applyAsInt(-5));
    }
}
