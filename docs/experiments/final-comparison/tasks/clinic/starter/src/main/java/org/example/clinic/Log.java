package org.example.clinic;

import java.util.ArrayList;
import java.util.List;

/** The log of the day. */
public final class Log {
    private final List<String> lines = new ArrayList<>();

    public void add(String line) {
        lines.add(line);
    }

    public List<String> lines() {
        return List.copyOf(lines);
    }
}
