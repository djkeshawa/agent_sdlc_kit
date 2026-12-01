package demo;

import static org.junit.Assert.assertEquals;

import org.junit.BeforeClass;
import org.junit.Test;

public class HalfTest {
    @BeforeClass
    public static void ready() {
        assertEquals(1, Calc.half(4));
    }

    @Test
    public void zero() {
        assertEquals(0, Calc.half(0));
    }
}
