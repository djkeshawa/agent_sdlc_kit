package org.example.buses;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/** The days on which a bus runs. See the README. */
public record Service(Set<DayOfWeek> weekdays, LocalDate first, LocalDate last, Set<LocalDate> alsoOn, Set<LocalDate> notOn) {}
