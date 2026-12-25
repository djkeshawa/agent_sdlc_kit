package org.example.clinic;

import java.util.List;
import java.util.Optional;

/** Calls the patients in: urgent ones first, then who has waited longest. */
public final class CallDesk {
    private final WaitingRoom room;
    private final Log log;

    public CallDesk(WaitingRoom room, Log log) {
        this.room = room;
        this.log = log;
    }

    public Optional<Patient> callNext() {
        List<Patient> waiting = room.waiting();
        Optional<Patient> next = waiting.stream().filter(Patient::urgent).findFirst().or(() -> waiting.stream().findFirst());
        next.ifPresent(patient -> {
            room.leave(patient);
            log.add("[CALLS] #" + patient.number() + " called");
        });
        return next;
    }
}
