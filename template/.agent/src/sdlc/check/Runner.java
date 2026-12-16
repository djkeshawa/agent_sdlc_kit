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

        // The build may choose the test classes itself, so no class that extends the file is judged: why, as the start of a sentence this ends.
        static Heirs settings(String why) {
            return none(why + SETTINGS);
        }

        static final String SETTINGS = ", so the classes that extend it are not judged";

        // Whether the build's settings, so read, stood pass B down (on either side of the change, the side as it was too).
        boolean bySettings() {
            return files.isEmpty() && why != null && why.endsWith(SETTINGS);
        }

        // Whether the file's class is abstract could not be told: why.
        static Heirs unknown(String why) {
            return new Heirs(Map.of(), why, List.of(), false, null);
        }
    }

    default boolean measuresLines() {
        return false;
    }

    // One run of the module's test files with JaCoCo, which leaves its report at Lines.REPORT in the module: null, or why it did not.
    default String coverage(Path checkout, String module, List<String> files, int timeoutSeconds, String session) {
        return "this runner does not measure lines";
    }

    default boolean runsAlone() {
        return false;
    }

    // How one reported case of a file is run alone: a filter for the runner, or why it cannot be.
    default Alone alone(String file, JUnitXml.Case c) {
        throw new UnsupportedOperationException("this runner runs no test alone");
    }

    default FileRun runAlone(Path checkout, String file, String filter, int timeoutSeconds) {
        throw new UnsupportedOperationException("this runner runs no test alone");
    }

    record Alone(String filter, String why) {}

    // timedOut: the seconds of the bound the run reached, 0 when it ended. alone: in a run before the change made of single runs, the seconds of the
    // bound the run of the file reached; 0 otherwise.
    // unloaded: where the runner reported the file that did not load as a case of its own, what it said; null otherwise.
    record FileRun(List<JUnitXml.Case> cases, String problem, boolean broken, String retriesUnknown, int timedOut, int alone, String unloaded, String isolationHint) {
        FileRun(List<JUnitXml.Case> cases, String problem, boolean broken, String retriesUnknown, int timedOut, int alone, String unloaded) {
            this(cases, problem, broken, retriesUnknown, timedOut, alone, unloaded, null);
        }

        // Keep the established build verdict intact. Only the advisory replay reads this hint.
        FileRun withHint(String hint) {
            return new FileRun(cases, problem, broken, retriesUnknown, timedOut, alone, unloaded, hint);
        }

        FileRun(List<JUnitXml.Case> cases, String problem, boolean broken, String retriesUnknown, int timedOut, int alone) {
            this(cases, problem, broken, retriesUnknown, timedOut, alone, null);
        }

        FileRun unloaded(String said) {
            return new FileRun(cases, problem, broken, retriesUnknown, timedOut, alone, said, isolationHint);
        }

        FileRun(List<JUnitXml.Case> cases, String problem) {
            this(cases, problem, false, null, 0, 0);
        }

        FileRun(List<JUnitXml.Case> cases, String problem, boolean broken) {
            this(cases, problem, broken, null, 0, 0);
        }

        FileRun(List<JUnitXml.Case> cases, String problem, boolean broken, String retriesUnknown) {
            this(cases, problem, broken, retriesUnknown, 0, 0);
        }

        static FileRun failed(String problem) {
            return new FileRun(List.of(), problem, false, null);
        }

        static FileRun broken(String problem) {
            return new FileRun(List.of(), problem, true, null);
        }

        static FileRun timedOut(int seconds) {
            return new FileRun(List.of(), "timed out after " + seconds + " s", false, null, seconds, 0);
        }
    }
}
