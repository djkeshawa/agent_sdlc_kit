package org.example.clinic;

import java.util.ArrayList;
import java.util.List;

/** The patients who wait, in the order of checking in. */
public final class WaitingRoom {
    private final Log log;
    private final List<Patient> waiting = new ArrayList<>();

    public WaitingRoom(Log log) {
        this.log = log;
    }

    public void checkIn(Patient patient) {
        if (waiting.stream().anyMatch(p -> p.number() == patient.number())) return;
        waiting.add(patient);
        log.add("[WAITING] #" + patient.number() + " checked in");
    }

    public List<Patient> waiting() {
        return List.copyOf(waiting);
    }

    void leave(Patient patient) {
        waiting.remove(patient);
    }
}
