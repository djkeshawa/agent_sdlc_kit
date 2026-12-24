package org.example.buses;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DriverSheetTest {
    @Test
    void hoursGoOnAfterMidnight() {
        Service fridays = new Service(Set.of(DayOfWeek.FRIDAY), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), Set.of(), Set.of());
        Trip trip = new Trip("N8", fridays, List.of(new Trip.Call("Market", 1435, true), new Trip.Call("Mill", 1470, true)));
        assertEquals("23:55 Market\n24:30 Mill", DriverSheet.of(trip));
    }
}
