# The next buses at a stop

The screens at our stops shall show the next buses. Add the class `org.example.buses.Departures` with

    public static List<Departure> next(List<Trip> trips, String stop, LocalDateTime from, int count)
    public record Departure(LocalDateTime time, String line, String destination) {}

`Departure` stands inside `Departures`.

- The list has the next `count` departures from the stop, or fewer if there are not so many. A bus that leaves exactly at `from` is in it.
  We look 24 hours ahead: a bus that leaves exactly 24 hours after `from` is not in it.
- On which days a trip runs, and what its times mean, stands in the README.
- Where a trip ends nobody can get on, so its last call is no departure. A call without boarding is none either.
- A trip can call at the same stop more than once. Each of these calls is a departure of its own.
- The destination is the last stop of the trip. A trip that ends at the stop where it began has the destination `Circle`.
- Departures are ordered by time. At the same time, lines that are plain numbers come first, by their number (2 before 10), then the other lines by name.
  If the line is the same too, they are ordered by destination.
- Some trips stand in our data twice. Departures with the same time, line and destination are shown once.
- The trips passed in stay as they are.
