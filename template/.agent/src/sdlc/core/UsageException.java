package sdlc.core;

public final class UsageException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** The exit code of a command that ends with this exception, or with a fault nobody expected (Main.run). */
    public static final int EXIT = 3;

    public UsageException(String message) {
        super(message);
    }
}
