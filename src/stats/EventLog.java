package stats;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class EventLog {

    private final List<Event> events = new ArrayList<>();

    public synchronized void record(Event event) {
        events.add(Objects.requireNonNull(event));
    }

    public synchronized List<Event> getEvents() {
        return List.copyOf(events);
    }

    public synchronized int size() {
        return events.size();
    }

    public void printEvents() {
        getEvents().forEach(System.out::println);
    }
}