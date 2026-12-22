import java.util.*;

public final class History {
    public record Event(String device, long tick, String value) {}
    public record Query(String device, long cutoff) {}

    public static List<String> lookup(List<Event> events, List<Query> queries) {
        var byDevice = new HashMap<String, TreeMap<Long, String>>();
        for (var e : events) {
            var times = byDevice.computeIfAbsent(e.device(), k -> new TreeMap<>());
            times.put(e.tick(), e.value());
        }
        List<String> out = new ArrayList<>();
        for (var q : queries) {
            var times = byDevice.get(q.device());
            var row = times == null ? null : times.floorEntry(q.cutoff());
            out.add(row == null ? null : row.getValue());
        }
        return out;
    }
}
