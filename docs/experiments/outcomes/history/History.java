import java.util.ArrayList;
import java.util.List;

public final class History {
    public record Event(String device, long tick, String value) {}
    public record Query(String device, long cutoff) {}

    public static List<String> lookup(List<Event> events, List<Query> queries) {
        List<String> result = new ArrayList<>();
        for (Query query : queries) {
            Event latest = null;
            for (Event event : events) {
                if (event.device().equals(query.device()) && event.tick() <= query.cutoff()
                        && (latest == null || event.tick() >= latest.tick())) {
                    latest = event;
                }
            }
            result.add(latest == null ? null : latest.value());
        }
        return result;
    }
}
