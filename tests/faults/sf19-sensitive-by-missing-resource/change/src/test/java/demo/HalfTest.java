package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class HalfTest {

    @Test
    void halves() throws IOException {
        Properties settings = new Properties();
        settings.load(Calc.class.getResourceAsStream("/calc.properties"));
        assertEquals("floor", settings.getProperty("rounding"));
        assertEquals(0, Calc.half(0));
    }
}
