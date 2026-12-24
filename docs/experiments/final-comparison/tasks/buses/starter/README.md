# Valley buses

Java 21, Maven. Tests: `mvn -q test`. A `Trip` is one journey of a bus on every day of its `Service`.

- The times of a trip are minutes after the midnight with which its service day begins. 1470 is half past midnight of the next
  day, and the trip still belongs to the service day before. The night coach to the coast is on the road for more than 48 hours.
- A service runs on its weekdays from its first to its last day, both included. It also runs on the days in `alsoOn`, whatever weekday or season
  that is. It does not run on the days in `notOn`; if a day stands in both, it does not run.
- We ignore the change of the clocks.
