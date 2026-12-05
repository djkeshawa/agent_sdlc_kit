package demo;

import java.util.stream.IntStream;

public class Calc {
    public static int half(int n) {
        return Math.floorDiv(n, 2);
    }

    public static int twice(int n) {
        return (n / 2) * 4;
    }

    public static IntStream samples() {
        return IntStream.of(2, 4);
    }
}
