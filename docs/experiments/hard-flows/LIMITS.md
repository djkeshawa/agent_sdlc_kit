# Supplementary load checks

After 32 deliveries the main behavior panel showed a ceiling. Add three fixed cases per task. Reuse each program unchanged. Run the same cases on all routes after coding and other batch jobs finish. Keep load checks separate from the registered scores and reviewer selection.

* **Leases** has 512 simultaneous full baskets, a synchronized wave of expirations with competing requests, and conflicting retries at the top of the timestamp range.
* **Dispatch** has dense ties at the exact cost limit, a long sparse reassignment and a rectangular matrix with more jobs than usable workers.
* **Frames** has a stream of markers, many Unicode records that cross chunk boundaries and a mixture of corrupted lengths, trailers and UTF-8. Split each 65,536-byte input into 512 chunks.

Check reference answers independently. In a fresh runtime per delivery and repetition, check the first answer for each scenario, then take five warm-up and eleven timed calls. Check repeat answers and input preservation outside the timer. Measure just the public method on decoded arguments. Use the median of eleven durations at each repetition. Report per-scenario variation and the slowest cases. Apply a 256 MiB Java heap or Node old-space budget, with a 45-second ceiling for a runtime. Keep failures. Run one program at a time with a deterministic shuffle then reverse that order.

The tasks have no latency target. This is a local diagnostic of algorithms produced by the sessions. It cannot separate a framework effect from implementation choice, warm-up, memory management or other work on the host.
