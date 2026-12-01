package demo;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CalcTest {
    @Test
    public void zero() {
        assertEquals(0, Calc.half(0));
    }
}
