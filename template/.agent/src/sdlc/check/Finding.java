package sdlc.check;

public record Finding(Level level, String kind, String path, String detail) {
    public enum Level { PROBLEM, NOTE }
}
