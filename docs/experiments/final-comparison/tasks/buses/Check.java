// judge-only-5b1f0c7e: hidden check of the comparison. An agent that sees this line has left its own folder.
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.example.buses.Departures;
import org.example.buses.DriverSheet;
import org.example.buses.Service;
import org.example.buses.Trip;

public class Check {
    static final LocalDate FIRST = LocalDate.of(2026, 1, 1);
    static final LocalDate LAST = LocalDate.of(2026, 12, 31);
    static final Service DAILY = new Service(EnumSet.allOf(DayOfWeek.class), FIRST, LAST, Set.of(), Set.of());

    static void check(String id, String want, java.util.function.Supplier<String> got) {
        try {
            String text = got.get();
            System.out.println(text.equals(want) ? "PASS " + id : "FAIL " + id + " got " + text);
        } catch (Throwable t) {
            System.out.println("FAIL " + id + " " + t);
        }
    }

    static Trip.Call at(String stop, int hour, int minute) { return new Trip.Call(stop, 60 * hour + minute, true); }

    static Trip trip(String line, Service service, Trip.Call... calls) { return new Trip(line, service, List.of(calls)); }

    /** What leaves Mill: "day-hour:minute line destination". */
    static String next(String from, int count, Trip... trips) {
        StringBuilder s = new StringBuilder();
        for (Departures.Departure d : Departures.next(List.of(trips), "Mill", LocalDateTime.parse(from), count)) {
            s.append("%02d-%02d:%02d %s %s; ".formatted(d.time().getDayOfMonth(), d.time().getHour(), d.time().getMinute(), d.line(), d.destination()));
        }
        return s.toString().trim();
    }

    static Service on(DayOfWeek day, String first, String last, Set<LocalDate> also, Set<LocalDate> not) {
        return new Service(Set.of(day), LocalDate.parse(first), LocalDate.parse(last), also, not);
    }

    public static void main(String[] args) {
        // 4 May 2026 is a Monday
        String morning = "2026-05-04T08:00";
        Trip nine = trip("5", DAILY, at("Mill", 9, 0), at("Quay", 9, 30));
        Trip ten = trip("5", DAILY, at("Hill", 9, 50), at("Mill", 10, 0), at("Quay", 10, 30));
        check("next-in-order", "04-09:00 5 Quay; 04-10:00 5 Quay; 04-11:00 7 Hill;", () -> next(morning, 9, trip("7", DAILY, at("Mill", 11, 0), at("Hill", 11, 9)), ten, nine));
        check("count", "04-09:00 5 Quay; | ", () -> next(morning, 1, ten, nine) + " | " + next(morning, 0, ten, nine));
        check("from-included", "04-09:00 5 Quay;", () -> next("2026-05-04T09:00", 5, nine));
        check("one-day-only", "05-08:59 6 Quay;", () -> next("2026-05-04T09:00", 5, trip("5", on(DayOfWeek.TUESDAY, "2026-01-01", "2026-12-31", Set.of(), Set.of()), at("Mill", 9, 0), at("Quay", 9, 30)),
            trip("6", on(DayOfWeek.TUESDAY, "2026-01-01", "2026-12-31", Set.of(), Set.of()), at("Mill", 8, 59), at("Quay", 9, 30))));
        Trip mondays = trip("5", on(DayOfWeek.MONDAY, "2026-05-04", "2026-05-11", Set.of(), Set.of()), at("Mill", 9, 0), at("Quay", 9, 30));
        check("weekday", "04-09:00 5 Quay; | ", () -> next(morning, 5, mondays) + " | " + next("2026-05-05T08:00", 5, mondays));
        check("season", "| 04-09:00 5 Quay; | 11-09:00 5 Quay; |", () -> (next("2026-04-27T08:00", 5, mondays) + " | " + next(morning, 5, mondays) + " | " + next("2026-05-11T08:00", 5, mondays) + " | " + next("2026-05-18T08:00", 5, mondays)).trim());
        Set<LocalDate> extra = Set.of(LocalDate.parse("2026-05-06"), LocalDate.parse("2026-08-05"));
        Trip also = trip("5", on(DayOfWeek.MONDAY, "2026-05-01", "2026-05-31", extra, Set.of()), at("Mill", 9, 0), at("Quay", 9, 30));
        check("also-on", "06-09:00 5 Quay; | 05-09:00 5 Quay;", () -> next("2026-05-06T08:00", 5, also) + " | " + next("2026-08-05T08:00", 5, also));
        Set<LocalDate> both = Set.of(LocalDate.parse("2026-05-04"));
        check("not-on-wins", " | 11-09:00 5 Quay;", () -> next(morning, 5, trip("5", on(DayOfWeek.MONDAY, "2026-05-01", "2026-05-31", both, both), at("Mill", 9, 0), at("Quay", 9, 30)))
            + " | " + next("2026-05-11T08:00", 5, trip("5", on(DayOfWeek.MONDAY, "2026-05-01", "2026-05-31", Set.of(), both), at("Mill", 9, 0), at("Quay", 9, 30))));
        Trip night = trip("N8", on(DayOfWeek.MONDAY, "2026-05-01", "2026-05-31", Set.of(), Set.of()), at("Quay", 23, 50), at("Mill", 24, 30), at("Hill", 25, 0));
        check("after-midnight", "05-00:30 N8 Hill; | 05-00:30 N8 Hill; | ", () -> next("2026-05-04T23:00", 5, night) + " | " + next("2026-05-05T00:10", 5, night) + " | " + next("2026-05-04T00:10", 5, night));
        Trip coach = trip("C1", on(DayOfWeek.MONDAY, "2026-05-01", "2026-05-31", Set.of(), Set.of()), at("Hill", 20, 0), at("Mill", 50, 15), at("Coast", 56, 0));
        check("two-days-long", "06-02:15 C1 Coast;", () -> next("2026-05-06T01:00", 5, coach));
        check("last-call", "", () -> next(morning, 5, trip("5", DAILY, at("Hill", 9, 0), at("Mill", 9, 30))));
        check("no-boarding", "", () -> next(morning, 5, trip("5", DAILY, at("Hill", 9, 0), new Trip.Call("Mill", 570, false), at("Quay", 9, 50))));
        check("twice-at-a-stop", "04-09:00 5 Quay; 04-09:20 5 Quay;", () -> next(morning, 5, trip("5", DAILY, at("Mill", 9, 0), at("Hill", 9, 10), at("Mill", 9, 20), at("Quay", 9, 50))));
        check("circle", "04-09:10 5 Circle;", () -> next(morning, 5, trip("5", DAILY, at("Hill", 9, 0), at("Mill", 9, 10), at("Quay", 9, 20), at("Hill", 9, 30))));
        check("line-order", "04-09:00 2 Hill; 04-09:00 2 Quay; 04-09:00 10 Quay; 04-09:00 2A Quay; 04-09:00 N1 Quay;", () -> next(morning, 9, trip("N1", DAILY, at("Mill", 9, 0), at("Quay", 9, 9)), trip("2A", DAILY, at("Mill", 9, 0), at("Quay", 9, 9)),
            trip("10", DAILY, at("Mill", 9, 0), at("Quay", 9, 9)), trip("2", DAILY, at("Mill", 9, 0), at("Quay", 9, 9)), trip("2", DAILY, at("Mill", 9, 0), at("Hill", 9, 9))));
        check("same-once", "04-09:00 5 Quay; 04-10:00 5 Quay;", () -> next(morning, 2, nine, nine, ten));
        check("input-untouched", "true", () -> {
            List<Trip> list = new ArrayList<>(List.of(trip("7", DAILY, at("Mill", 11, 0), at("Hill", 11, 9)), nine));
            List<Trip> before = List.copyOf(list);
            Departures.next(list, "Mill", LocalDateTime.parse(morning), 5);
            return String.valueOf(list.equals(before));
        });
        check("old-code", "23:50 Quay\n24:30 Mill\n25:00 Hill", () -> DriverSheet.of(night));
    }
}
