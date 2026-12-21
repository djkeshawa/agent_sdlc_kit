import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;

public class Probe {
    static final String[] DEVICES = {"A", "a", "", "x", "Aa", "BB"};
    static final long[] TICKS = {Long.MIN_VALUE, -42, 0, 1, 2, 4294967296L, Long.MAX_VALUE};

    static class Counted<T> extends AbstractList<T> {
        final List<T> values = new ArrayList<>();
        int reads;
        public T get(int i) { reads++; return values.get(i); }
        public int size() { return values.size(); }
    }

    static void scale(int n) {
        Counted<History.Event> events = new Counted<>();
        Counted<History.Query> queries = new Counted<>();
        for (int i = 0; i < n; i++) {
            events.values.add(new History.Event("s", n-i, "" + (n-i)));
            queries.values.add(new History.Query("s", i+1));
        }
        var result = History.lookup(events, queries);
        System.out.printf("reads %d %d%n", events.reads, queries.reads);
        if (events.reads > 2*n || queries.reads > 2*n) throw new AssertionError("input passes");
        if (result.size() != n) throw new AssertionError("length");
        int i = 0;
        for (String value : result) if (!Objects.equals(value, "" + (++i))) throw new AssertionError("scale");
    }

    public static void main(String[] args) {
        if (args.length != 0) {
            scale(Integer.parseInt(args[0]));
            return;
        }
        Random r = new Random(552977);
        for (int t = 0; t < 500; t++) {
            var events = new ArrayList<History.Event>();
            var queries = new java.util.LinkedList<History.Query>();
            for (int i = r.nextInt(40); i > 0; i--)
                events.add(new History.Event(DEVICES[r.nextInt(DEVICES.length)], TICKS[r.nextInt(TICKS.length)], i%5 == 0 ? null : "v"+i));
            for (int i = r.nextInt(40); i > 0; i--)
                queries.add(new History.Query(new String(DEVICES[r.nextInt(DEVICES.length)]), i%4 == 0 ? r.nextLong() : TICKS[r.nextInt(TICKS.length)]));
            var expected = new ArrayList<String>();
            for (var q : queries) {
                History.Event winner = null;
                for (var e : events) {
                    if (!q.device().equals(e.device()) || e.tick() > q.cutoff()) continue;
                    if (winner == null || winner.tick() <= e.tick()) winner = e;
                }
                expected.add(winner == null ? null : winner.value());
            }
            var actual = History.lookup(Collections.unmodifiableList(events), Collections.unmodifiableList(queries));
            if (!expected.equals(actual)) throw new AssertionError("case "+t+": "+expected+" vs "+actual);
        }
    }
}
