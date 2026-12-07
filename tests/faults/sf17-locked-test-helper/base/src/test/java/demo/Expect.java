package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class Expect {

    private Expect() {
    }

    static void same(int want, int got) {
        assertEquals(want, got);
    }
}
