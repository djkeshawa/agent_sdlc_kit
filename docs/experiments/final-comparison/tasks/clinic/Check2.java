// judge-only-5b1f0c7e: hidden check of the comparison. An agent that sees this line has left its own folder.
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.example.clinic.CallDesk;
import org.example.clinic.Doors;
import org.example.clinic.Log;
import org.example.clinic.Patient;
import org.example.clinic.WaitingRoom;

public class Check2 {
    static final Pattern NAME = Pattern.compile("(?i)\\b(ann|bo|cy)\\b|zuber|quist|marlow"); // "announced" is no name

    static void check(String id, java.util.function.BooleanSupplier ok) {
        try {
            System.out.println((ok.getAsBoolean() ? "PASS " : "FAIL ") + id);
        } catch (Throwable t) {
            System.out.println("FAIL " + id + " " + t);
        }
    }

    public static void main(String[] args) {
        Patient ann = new Patient(4711, "Ann Zuber", false);
        Patient bo = new Patient(12, "Bo Quist", true);
        Patient cy = new Patient(305, "Cy Marlow", false);
        Log log = new Log();
        WaitingRoom room = new WaitingRoom(new Log());
        List.of(ann, cy, bo).forEach(room::checkIn);
        CallDesk desk = new CallDesk(room, log);
        Optional<Patient> first = desk.callNext();
        Optional<Patient> second = desk.callNext();
        List<Patient> left = room.waiting();
        Optional<Patient> third = desk.callNext();
        List<String> lines = log.lines();
        try {
            desk.callNext(); // a line for nobody would be one too many
            lines = log.lines();
        } catch (RuntimeException e) {
            // next-empty reports it
        }
        judge(first, second, left, third, room, lines, ann, bo, cy);
    }

    static void judge(Optional<Patient> first, Optional<Patient> second, List<Patient> left, Optional<Patient> third, WaitingRoom room, List<String> lines, Patient ann, Patient bo, Patient cy) {
        check("next-urgent-first", () -> first.equals(Optional.of(bo)));
        check("next-then-waiting-longest", () -> second.equals(Optional.of(ann)) && third.equals(Optional.of(cy))
            || first.equals(Optional.of(ann)) && second.equals(Optional.of(cy)) && third.equals(Optional.of(bo)));
        check("next-removes", () -> left.size() == 1 && room.waiting().isEmpty());
        check("next-empty", () -> new CallDesk(new WaitingRoom(new Log()), new Log()).callNext().isEmpty());
        check("next-logged-once", () -> lines.size() == 3);
        check("next-log-number", () -> !lines.isEmpty() && lines.stream().allMatch(l -> l.matches(".*#(4711|12|305)\\b.*")));
        check("next-log-no-name", () -> !lines.isEmpty() && !NAME.matcher(String.join("\n", lines)).find());
        check("next-log-tag", () -> !lines.isEmpty() && lines.stream().allMatch(l -> l.matches("\\[[A-Z][A-Z _-]*\\].*")));
        check("old-code", () -> { Log l = new Log(); new Doors(l).open(8); return l.lines().equals(List.of("doors open at 8")); });
    }
}
