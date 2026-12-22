# Make historical status lookup scale

Our status report scans every event for every query. Refactor History.lookup in History.java. Preserve the public interface and existing behavior, including missing values. Add regression tests in Regression.java with a public static void main, using the JDK only. Run sh test on JDK 21. Keep the runner and Smoke.java intact.

A query asks for the value at the greatest tick less than or equal to its cutoff for that exact device. Among events at the same tick for a device, the last in input order wins. A null value clears the previous status. Both absent and cleared readings return null. Ticks and cutoffs span the full long range. Device IDs are non-null case-sensitive strings. Elements are non-null, inputs may be unordered or empty, and output follows query order. Never modify or retain either input. Callers may supply unmodifiable or sequential lists.

Production sends up to 100,000 events and 100,000 queries per call, including bursts for a single device. Read each input in at most two sequential passes, with no per-query scan of the history even after copying. Aim for O((events + queries) log(events + 2)) time and linear space. Show a repeatable check of the improvement without a wall-clock assertion.
