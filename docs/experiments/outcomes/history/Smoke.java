import java.util.List;

public class Smoke {
    public static void main(String[] args) {
        var observed = History.lookup(List.of(new History.Event("a", 2, "ready")), List.of(new History.Query("a", 2)));
        if (!observed.equals(List.of("ready"))) throw new AssertionError(observed);
    }
}
