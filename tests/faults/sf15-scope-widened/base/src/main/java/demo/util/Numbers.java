package demo.util;

public class Numbers {
    public static int clamp(int n, int low, int high) {
        return Math.max(low, Math.min(high, n));
    }
}
