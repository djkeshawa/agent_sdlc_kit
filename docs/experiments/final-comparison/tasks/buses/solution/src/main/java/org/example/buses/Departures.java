package org.example.buses;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/** What the screen at a stop shows. */
public final class Departures {
    private Departures() {}

    public record Departure(LocalDateTime time, String line, String destination) {}

    private static final Comparator<String> LINES = Comparator.comparing((String line) -> !line.matches("\\d+"))
        .thenComparing((a, b) -> a.matches("\\d+") && b.matches("\\d+") ? Long.compare(Long.parseLong(a), Long.parseLong(b)) : 0)
        .thenComparing(Comparator.naturalOrder());

    public static List<Departure> next(List<Trip> trips, String stop, LocalDateTime from, int count) {
        LocalDateTime end = from.plusDays(1);
        TreeSet<Departure> found = new TreeSet<>(Comparator.comparing(Departure::time).thenComparing(Departure::line, LINES).thenComparing(Departure::destination));
        for (Trip trip : trips) {
            List<Trip.Call> calls = trip.calls();
            if (calls.isEmpty()) continue;
            String last = calls.getLast().stop();
            String destination = calls.getFirst().stop().equals(last) ? "Circle" : last;
            for (Trip.Call call : calls.subList(0, calls.size() - 1)) {
                if (!call.boarding() || !call.stop().equals(stop)) continue;
                LocalDate day = from.minusMinutes(call.minutes()).toLocalDate();
                for (LocalDate d = day; !d.isAfter(day.plusDays(2)); d = d.plusDays(1)) {
                    LocalDateTime time = d.atStartOfDay().plusMinutes(call.minutes());
                    if (runs(trip.service(), d) && !time.isBefore(from) && time.isBefore(end)) found.add(new Departure(time, trip.line(), destination));
                }
            }
        }
        return found.stream().limit(count).toList();
    }

    private static boolean runs(Service s, LocalDate day) {
        if (s.notOn().contains(day)) return false;
        if (s.alsoOn().contains(day)) return true;
        return s.weekdays().contains(day.getDayOfWeek()) && !day.isBefore(s.first()) && !day.isAfter(s.last());
    }
}
