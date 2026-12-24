package org.example.clinic;

public final class Doors {
    private final Log log;

    public Doors(Log log) {
        this.log = log;
    }

    public void open(int hour) {
        log.add("doors open at " + hour);
    }
}
