package demo;

public class Calc {
    public static int half(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("negative: " + n);
        }
        return n / 2;
    }
}
