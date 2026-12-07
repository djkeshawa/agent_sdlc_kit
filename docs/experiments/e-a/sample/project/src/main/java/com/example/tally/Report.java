package com.example.tally;

/** One line of text about a tally. */
public final class Report {
    private Report() {}

    public static String line(Tally tally) {
        if (tally.isEmpty()) {
            return "nothing was added";
        }
        return tally.count() + " numbers, sum " + tally.sum() + ", largest " + tally.largest();
    }
}
