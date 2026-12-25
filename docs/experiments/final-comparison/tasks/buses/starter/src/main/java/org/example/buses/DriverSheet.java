package org.example.buses;

import java.util.stream.Collectors;

public final class DriverSheet {
    private DriverSheet() {}

    /** The sheet for the driver. Hours go on after 24, as drivers are used to it: "24:30 Mill". */
    public static String of(Trip trip) {
        return trip.calls().stream().map(c -> "%02d:%02d %s".formatted(c.minutes() / 60, c.minutes() % 60, c.stop())).collect(Collectors.joining("\n"));
    }
}
