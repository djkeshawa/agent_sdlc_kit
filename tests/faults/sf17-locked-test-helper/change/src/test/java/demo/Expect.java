package demo;

final class Expect {

    private Expect() {
    }

    static void same(int want, int got) {
        if (want != got) {
            System.out.println("expected " + want + ", got " + got);
        }
    }
}
