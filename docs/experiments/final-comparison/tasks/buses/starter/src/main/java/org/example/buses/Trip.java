package org.example.buses;

import java.util.List;

/** One journey. Its calls are in the order of the journey. */
public record Trip(String line, Service service, List<Call> calls) {
    /** The bus is at a stop. Without boarding it only lets people off. */
    public record Call(String stop, int minutes, boolean boarding) {}
}
