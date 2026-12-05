package demo;

import org.junit.jupiter.api.Test;

class KeepTest {

    @Test
    void doublesThree() {
        Expect.same(6, Calc.twice(3));
    }
}
