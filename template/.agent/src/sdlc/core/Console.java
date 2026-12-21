package sdlc.core;

public interface Console {
    void out(String line);

    void err(String line);

    default int fail(String line) {
        err(line);
        return 1;
    }

    default int done(String line) {
        out(line);
        return 0;
    }

    Console TERMINAL = new Console() {
        public void out(String line) { System.out.println(line); }
        public void err(String line) { System.err.println(line); }
    };
}
