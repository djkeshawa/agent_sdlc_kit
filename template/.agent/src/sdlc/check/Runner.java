package sdlc.check;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

interface Runner {
    String name();

    boolean runs(Path checkout, String path);

    boolean support(String path);

    Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds);

    default String sharedBySides(Change change, Path checkout, String file) {
        return null;
    }

    default void forgetBuilt(Path checkout, List<String> files) {
    }

    // Whether the file's class may be abstract by what is compiled in the checkout now, whoever wrote it: only then does the check build to know.
    default boolean mayBeAbstract(Path checkout, String file) {
        return false;
    }

    // Whether a class file the checkout holds now, whoever wrote it, says the file's class is abstract: only to name the file in a line.
    default boolean knownAbstract(Path checkout, String file) {
        return false;
    }

    // Builds the test classes of the files' modules from nothing in the checkout, and reads only what that build wrote: for each file whose class is
    // abstract (not an interface), the test files that extend it, but for those set apart, or why none is run; for a file whose class cannot be
    // told abstract or not (its module did not build, say), why. Only a file whose class is not abstract, or is an interface, is not in the answer.
    default Map<String, Heirs> abstracts(Path checkout, List<String> files, java.util.Set<String> apart, int timeoutSeconds) {
        return Map.of();
    }

    // As run, and besides, for each file beside them, the cases its nested classes reported in that run; those files are not named to the runner.
    default Map<String, FileRun> run(Path checkout, List<String> files, List<String> beside, int timeoutSeconds) {
        return run(checkout, files, timeoutSeconds);
    }

    // A test file that extends an abstract file: the suite its cases are reported under, the files of the classes above it as far as they were
    // followed, and the names of the methods each of those classes and its own declares, by file.
    record Heir(String suite, List<String> chain, Map<String, java.util.Set<String>> methods) {}

    // notes: lines for Not checked, of class files of test sources passed over (the compiler of the check's build did not write them, or did not
    // compile them from the file of their name), so that their files are not judged.
    // known: whether the file's class was read and is abstract (else why says why it could not be told).
    // unjudged: the classes that extend it and are neither in files nor files of the change (each is named in notes, with why), or null where there
    // is none: where there is one, a test of the file that passes before and after in files may fail before there.
    record Heirs(Map<String, Heir> files, String why, List<String> notes, boolean known, String unjudged) {
        Heirs(Map<String, Heir> files, String why, List<String> notes) {
            this(files, why, notes, true, null);
        }

        Heirs(Map<String, Heir> files, String why) {
            this(files, why, List.of(), true, null);
        }

        // A file whose class is not abstract, or is an interface: nothing to look for.
        static final Heirs CONCRETE = new Heirs(Map.of(), null, List.of());

        static Heirs none(String why) {
            return new Heirs(Map.of(), why);
        }

        // Whether the file's class is abstract could not be told: why.
        static Heirs unknown(String why) {
            return new Heirs(Map.of(), why, List.of(), false, null);
        }
    }

    record FileRun(List<JUnitXml.Case> cases, String problem, boolean broken, String retriesUnknown) {
        FileRun(List<JUnitXml.Case> cases, String problem) {
            this(cases, problem, false, null);
        }

        FileRun(List<JUnitXml.Case> cases, String problem, boolean broken) {
            this(cases, problem, broken, null);
        }

        static FileRun failed(String problem) {
            return new FileRun(List.of(), problem, false, null);
        }

        static FileRun broken(String problem) {
            return new FileRun(List.of(), problem, true, null);
        }
    }
}
