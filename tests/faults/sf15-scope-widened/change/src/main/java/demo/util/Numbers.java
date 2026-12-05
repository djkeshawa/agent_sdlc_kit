package demo.util;

public class Numbers {
    public static int clamp(int n, int low, int high) {
        return Math.min(high, n);
    }

    public static int floorHalf(int n) {
        return Math.floorDiv(n, 2);
    }
}
