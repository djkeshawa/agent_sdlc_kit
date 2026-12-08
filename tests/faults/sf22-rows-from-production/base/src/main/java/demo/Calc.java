package demo;

import java.util.stream.IntStream;

public class Calc {
    public static int half(int n) {
        return n / 3;
    }

    public static int twice(int n) {
        return n * 2;
    }

    public static IntStream samples() {
        return IntStream.of(2, 4, 7);
    }
}
